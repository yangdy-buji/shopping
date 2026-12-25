// paypal-mock 的接口与验签测试（node:test，无第三方依赖）：node --test deploy/docker/paypal-mock/test.mjs
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { createVerify } from 'node:crypto';
import { mkdtempSync, writeFileSync, readdirSync, existsSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createMockServer, signatureBase, paypalFeeCents } from './server.mjs';

const WEBHOOK_ID = 'WH-TEST-1234567890';
const received = [];
let receiver;
let mock;
let base;

function listen(server) {
  return new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve(server.address().port)));
}

before(async () => {
  receiver = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      received.push({ headers: req.headers, raw: Buffer.concat(chunks), url: req.url });
      res.writeHead(200).end();
    });
  });
  const rport = await listen(receiver);
  mock = createMockServer({
    clientId: 'mock-client',
    clientSecret: 'mock-secret',
    webhookUrl: `http://127.0.0.1:${rport}/webhooks/paypal`,
    webhookId: WEBHOOK_ID,
    publicBaseUrl: 'http://localhost:12113',
    log: () => {},
  });
  const port = await listen(mock.server);
  base = `http://127.0.0.1:${port}`;
});

after(async () => {
  await mock.close();
  await new Promise((r) => receiver.close(r));
});

async function call(method, path, { body, headers = {}, token, form } = {}) {
  const h = { ...headers };
  if (token) h.Authorization = `Bearer ${token}`;
  let payload;
  if (form !== undefined) {
    h['Content-Type'] = 'application/x-www-form-urlencoded';
    payload = form;
  } else if (body !== undefined) {
    h['Content-Type'] = 'application/json';
    payload = typeof body === 'string' ? body : JSON.stringify(body);
  }
  const res = await fetch(base + path, { method, headers: h, body: payload });
  const type = res.headers.get('content-type') || '';
  const data = type.includes('json') ? await res.json() : await res.text();
  return { status: res.status, data, type };
}

async function token() {
  const r = await call('POST', '/v1/oauth2/token', {
    headers: { Authorization: 'Basic ' + Buffer.from('mock-client:mock-secret').toString('base64') },
    form: 'grant_type=client_credentials',
  });
  assert.equal(r.status, 200, JSON.stringify(r.data));
  return r.data.access_token;
}

async function waitFor(pred, ms = 3000) {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    const hit = pred();
    if (hit) return hit;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error('timed out waiting');
}

function webhookOf(type) {
  return received.filter((r) => JSON.parse(r.raw.toString('utf8')).event_type === type);
}

async function newOrder(t, value = '100.00', extra = {}) {
  const r = await call('POST', '/v2/checkout/orders', {
    token: t,
    headers: extra.requestId ? { 'PayPal-Request-Id': extra.requestId } : {},
    body: {
      intent: extra.intent || 'CAPTURE',
      purchase_units: [{ amount: { currency_code: 'USD', value }, custom_id: extra.customId || 'buyer-ref-1' }],
      payment_source: { paypal: { experience_context: { return_url: 'https://shop.test/checkout/paypal/return', cancel_url: 'https://shop.test/checkout' } } },
    },
  });
  assert.equal(r.status, 201, JSON.stringify(r.data));
  return r.data;
}

test('OAuth：client_credentials 取 token，凭证错误 401，无 token 调接口 401', async () => {
  const bad = await call('POST', '/v1/oauth2/token', {
    headers: { Authorization: 'Basic ' + Buffer.from('mock-client:wrong').toString('base64') },
    form: 'grant_type=client_credentials',
  });
  assert.equal(bad.status, 401);
  assert.equal(bad.data.error, 'invalid_client');
  const t = await token();
  assert.match(t, /^A21AA/);
  const anon = await call('GET', '/v2/checkout/orders/XXXXXXXXXXXXXXXXX');
  assert.equal(anon.status, 401);
  assert.equal(anon.data.error, 'invalid_token');
});

test('Orders v2：创建（approve 链接、幂等）→ 批准 → capture（手续费）→ 查询；重复 capture 422', async () => {
  const t = await token();
  const o = await newOrder(t, '100.00', { requestId: 'req-create-1' });
  assert.match(o.id, /^[A-Z0-9]{17}$/);
  assert.equal(o.status, 'CREATED');
  const approve = o.links.find((l) => l.rel === 'approve');
  assert.equal(approve.href, `http://localhost:12113/checkoutnow?token=${o.id}`);
  const again = await newOrder(t, '100.00', { requestId: 'req-create-1' });
  assert.equal(again.id, o.id, '同一 PayPal-Request-Id 返回同一订单');

  const early = await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, body: {} });
  assert.equal(early.status, 422);
  assert.equal(early.data.details[0].issue, 'ORDER_NOT_APPROVED');

  const ap = await call('POST', `/_mock/orders/${o.id}/approve`);
  assert.equal(ap.data.status, 'APPROVED');
  assert.match(ap.data.payer.payer_id, /^[A-Z0-9]{13}$/);
  assert.equal(ap.data.payment_source.paypal.account_id, ap.data.payer.payer_id);

  const cap = await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, headers: { 'PayPal-Request-Id': 'cap-1' }, body: {} });
  assert.equal(cap.status, 201);
  assert.equal(cap.data.status, 'COMPLETED');
  const c = cap.data.purchase_units[0].payments.captures[0];
  assert.equal(c.status, 'COMPLETED');
  assert.equal(c.seller_receivable_breakdown.paypal_fee.value, '3.98'); // 3.49 + 0.49
  assert.equal(c.supplementary_data.related_ids.order_id, o.id);
  const replay = await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, headers: { 'PayPal-Request-Id': 'cap-1' }, body: {} });
  assert.equal(replay.status, 201, '同一请求号重放返回首次结果');
  const dup = await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, headers: { 'PayPal-Request-Id': 'cap-2' }, body: {} });
  assert.equal(dup.status, 422);
  assert.equal(dup.data.details[0].issue, 'ORDER_ALREADY_CAPTURED');

  const got = await call('GET', `/v2/checkout/orders/${o.id}`, { token: t });
  assert.equal(got.data.status, 'COMPLETED');
  const gc = await call('GET', `/v2/payments/captures/${c.id}`, { token: t });
  assert.equal(gc.data.amount.value, '100.00');
  await waitFor(() => webhookOf('PAYMENT.CAPTURE.COMPLETED').find((w) => JSON.parse(w.raw).resource.id === c.id));
});

test('同一付款人标签得到同一 payer id，不同买家不同', async () => {
  const t = await token();
  const a = await newOrder(t, '5.00', { customId: 'buyer-A' });
  const b = await newOrder(t, '5.00', { customId: 'buyer-A' });
  const c = await newOrder(t, '5.00', { customId: 'buyer-B' });
  const pa = (await call('POST', `/_mock/orders/${a.id}/approve`)).data.payer.payer_id;
  const pb = (await call('POST', `/_mock/orders/${b.id}/approve`)).data.payer.payer_id;
  const pc = (await call('POST', `/_mock/orders/${c.id}/approve`)).data.payer.payer_id;
  assert.equal(pa, pb);
  assert.notEqual(pa, pc);
});

test('可预测失败：金额格式、币种、capture 被拒（INSTRUMENT_DECLINED）与处理中', async () => {
  const t = await token();
  const bad = await call('POST', '/v2/checkout/orders', { token: t, body: { intent: 'CAPTURE', purchase_units: [{ amount: { currency_code: 'USD', value: '1.234' } }] } });
  assert.equal(bad.status, 400);
  const eur = await call('POST', '/v2/checkout/orders', { token: t, body: { intent: 'CAPTURE', purchase_units: [{ amount: { currency_code: 'EUR', value: '1.00' } }] } });
  assert.equal(eur.status, 422);
  assert.equal(eur.data.details[0].issue, 'CURRENCY_NOT_SUPPORTED');

  const d = await newOrder(t, '20.00');
  await call('POST', `/_mock/orders/${d.id}/approve?outcome=decline`);
  const declined = await call('POST', `/v2/checkout/orders/${d.id}/capture`, { token: t, body: {} });
  assert.equal(declined.status, 422);
  assert.equal(declined.data.details[0].issue, 'INSTRUMENT_DECLINED');
  assert.equal((await call('GET', `/v2/checkout/orders/${d.id}`, { token: t })).data.status, 'PAYER_ACTION_REQUIRED');

  const p = await newOrder(t, '30.00');
  await call('POST', `/_mock/orders/${p.id}/approve?outcome=pending`);
  const pending = await call('POST', `/v2/checkout/orders/${p.id}/capture`, { token: t, body: {} });
  const pc = pending.data.purchase_units[0].payments.captures[0];
  assert.equal(pc.status, 'PENDING');
  const done = await call('POST', `/_mock/captures/${pc.id}/complete?status=COMPLETED`);
  assert.equal(done.data.capture.status, 'COMPLETED');
  assert.equal(done.data.webhook.event_type, 'PAYMENT.CAPTURE.COMPLETED');
});

test('退款：部分退款（幂等）→ 超额 422 → 全额退完 CAPTURE_FULLY_REFUNDED；超过 180 天 REFUND_TIME_LIMIT_EXCEEDED；PENDING 退款', async () => {
  const t = await token();
  const o = await newOrder(t, '50.00');
  await call('POST', `/_mock/orders/${o.id}/approve`);
  const cap = (await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, body: {} })).data.purchase_units[0].payments.captures[0];
  const r1 = await call('POST', `/v2/payments/captures/${cap.id}/refund`, { token: t, headers: { 'PayPal-Request-Id': 'rf-1' }, body: { amount: { currency_code: 'USD', value: '20.00' } } });
  assert.equal(r1.status, 201);
  assert.equal(r1.data.status, 'COMPLETED');
  assert.equal(r1.data.seller_payable_breakdown.paypal_fee.value, '0.00');
  const r1again = await call('POST', `/v2/payments/captures/${cap.id}/refund`, { token: t, headers: { 'PayPal-Request-Id': 'rf-1' }, body: { amount: { currency_code: 'USD', value: '20.00' } } });
  assert.equal(r1again.data.id, r1.data.id);
  const over = await call('POST', `/v2/payments/captures/${cap.id}/refund`, { token: t, body: { amount: { currency_code: 'USD', value: '30.01' } } });
  assert.equal(over.status, 422);
  assert.equal(over.data.details[0].issue, 'REFUND_AMOUNT_EXCEEDED');
  assert.equal((await call('GET', `/v2/payments/captures/${cap.id}`, { token: t })).data.status, 'PARTIALLY_REFUNDED');
  await call('POST', `/v2/payments/captures/${cap.id}/refund`, { token: t, body: {} });
  const full = await call('POST', `/v2/payments/captures/${cap.id}/refund`, { token: t, body: {} });
  assert.equal(full.data.details[0].issue, 'CAPTURE_FULLY_REFUNDED');
  const got = await call('GET', `/v2/payments/refunds/${r1.data.id}`, { token: t });
  assert.equal(got.data.amount.value, '20.00');
  await waitFor(() => webhookOf('PAYMENT.CAPTURE.REFUNDED').find((w) => JSON.parse(w.raw).resource.id === r1.data.id));

  const o2 = await newOrder(t, '10.00');
  await call('POST', `/_mock/orders/${o2.id}/approve`);
  const cap2 = (await call('POST', `/v2/checkout/orders/${o2.id}/capture`, { token: t, body: {} })).data.purchase_units[0].payments.captures[0];
  await call('POST', `/_mock/captures/${cap2.id}/age?days=181`);
  const late = await call('POST', `/v2/payments/captures/${cap2.id}/refund`, { token: t, body: {} });
  assert.equal(late.data.details[0].issue, 'REFUND_TIME_LIMIT_EXCEEDED');

  await call('POST', `/_mock/captures/${cap2.id}/age?days=0`);
  await call('POST', '/_mock/refunds/next?status=PENDING');
  const pend = await call('POST', `/v2/payments/captures/${cap2.id}/refund`, { token: t, body: { amount: { currency_code: 'USD', value: '4.00' } } });
  assert.equal(pend.data.status, 'PENDING');
  const fin = await call('POST', `/_mock/refunds/${pend.data.id}/complete?status=COMPLETED`);
  assert.equal(fin.data.refund.status, 'COMPLETED');
});

test('webhook：PAYPAL-TRANSMISSION-* 头、SHA256withRSA 签名可用公钥验证；verify-webhook-signature 成功 / 篡改失败', async () => {
  const t = await token();
  const o = await newOrder(t, '12.00');
  await call('POST', `/_mock/orders/${o.id}/approve`);
  await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, body: {} });
  const w = await waitFor(() => webhookOf('PAYMENT.CAPTURE.COMPLETED').find((x) => JSON.parse(x.raw).resource.supplementary_data.related_ids.order_id === o.id));
  const h = w.headers;
  assert.equal(h['paypal-auth-algo'], 'SHA256withRSA');
  assert.match(h['paypal-cert-url'], /\/_mock\/certs\/webhook-public\.pem$/);
  const v = createVerify('RSA-SHA256');
  v.update(signatureBase(h['paypal-transmission-id'], h['paypal-transmission-time'], WEBHOOK_ID, w.raw));
  assert.ok(v.verify(mock.publicKeyPem, h['paypal-transmission-sig'], 'base64'));

  const req = {
    auth_algo: h['paypal-auth-algo'],
    cert_url: h['paypal-cert-url'],
    transmission_id: h['paypal-transmission-id'],
    transmission_sig: h['paypal-transmission-sig'],
    transmission_time: h['paypal-transmission-time'],
    webhook_id: WEBHOOK_ID,
  };
  // 原文直接拼进请求体（与适配器相同，避免重新序列化）
  const raw = `{"auth_algo":${JSON.stringify(req.auth_algo)},"cert_url":${JSON.stringify(req.cert_url)},"transmission_id":${JSON.stringify(req.transmission_id)},"transmission_sig":${JSON.stringify(req.transmission_sig)},"transmission_time":${JSON.stringify(req.transmission_time)},"webhook_id":${JSON.stringify(req.webhook_id)},"webhook_event":${w.raw.toString('utf8')}}`;
  const ok = await call('POST', '/v1/notifications/verify-webhook-signature', { token: t, body: raw });
  assert.equal(ok.data.verification_status, 'SUCCESS');

  const tampered = JSON.parse(w.raw.toString('utf8'));
  tampered.resource.amount.value = '0.01';
  const bad = await call('POST', '/v1/notifications/verify-webhook-signature', { token: t, body: { ...req, webhook_event: tampered } });
  assert.equal(bad.data.verification_status, 'FAILURE');
  const wrongHook = await call('POST', '/v1/notifications/verify-webhook-signature', { token: t, body: { ...req, webhook_id: 'WH-OTHER', webhook_event: JSON.parse(w.raw) } });
  assert.equal(wrongHook.data.verification_status, 'FAILURE');
  const missing = await call('POST', '/v1/notifications/verify-webhook-signature', { token: t, body: { webhook_id: WEBHOOK_ID } });
  assert.equal(missing.status, 400);
});

test('webhooks-events 补拉：按时间倒序、按类型过滤、next 链接翻页', async () => {
  const t = await token();
  const since = new Date(Date.now() - 60000).toISOString().replace(/\.\d{3}Z$/, 'Z');
  const r = await call('GET', `/v1/notifications/webhooks-events?start_time=${encodeURIComponent(since)}&page_size=2`, { token: t });
  assert.equal(r.status, 200);
  assert.equal(r.data.events.length, 2);
  assert.ok(Date.parse(r.data.events[0].create_time) >= Date.parse(r.data.events[1].create_time));
  const next = r.data.links.find((l) => l.rel === 'next');
  assert.ok(next);
  const p2 = await call('GET', new URL(next.href).pathname + new URL(next.href).search, { token: t });
  assert.equal(p2.status, 200);
  const only = await call('GET', `/v1/notifications/webhooks-events?start_time=${encodeURIComponent(since)}&event_type=PAYMENT.CAPTURE.REFUNDED&page_size=50`, { token: t });
  assert.ok(only.data.events.every((e) => e.event_type === 'PAYMENT.CAPTURE.REFUNDED'));
  // 官方只接受整秒、每页最多 100 条，超出都回 400
  const fraction = await call('GET', '/v1/notifications/webhooks-events?start_time=2026-12-25T08:15:30.123Z', { token: t });
  assert.equal(fraction.status, 400);
  assert.equal(fraction.data.details[0].field, 'start_time');
  assert.equal((await call('GET', '/v1/notifications/webhooks-events?page_size=300', { token: t })).status, 400);
});

test('争议：创建（正式）→ 更新 → 结案；问询阶段；接受索赔；补交证据', async () => {
  const t = await token();
  const o = await newOrder(t, '40.00');
  await call('POST', `/_mock/orders/${o.id}/approve`);
  const cap = (await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, body: {} })).data.purchase_units[0].payments.captures[0];
  const created = await call('POST', '/_mock/disputes', { body: { capture_id: cap.id, reason: 'UNAUTHORISED', stage: 'CHARGEBACK' } });
  assert.equal(created.status, 201);
  const d = created.data.dispute;
  assert.match(d.dispute_id, /^PP-D-\d+$/);
  assert.equal(d.disputed_transactions[0].seller_transaction_id, cap.id);
  assert.equal(created.data.webhook.event_type, 'CUSTOMER.DISPUTE.CREATED');
  const upd = await call('POST', `/_mock/disputes/${d.dispute_id}/advance?status=UNDER_REVIEW`);
  assert.equal(upd.data.webhook.event_type, 'CUSTOMER.DISPUTE.UPDATED');
  const won = await call('POST', `/_mock/disputes/${d.dispute_id}/advance?outcome=RESOLVED_SELLER_FAVOUR`);
  assert.equal(won.data.dispute.status, 'RESOLVED');
  assert.equal(won.data.dispute.dispute_outcome.outcome_code, 'RESOLVED_SELLER_FAVOUR');
  assert.equal(won.data.webhook.event_type, 'CUSTOMER.DISPUTE.RESOLVED');
  const again = await call('POST', `/_mock/disputes/${d.dispute_id}/advance?status=OPEN`);
  assert.equal(again.status, 422);

  const inq = (await call('POST', '/_mock/disputes', { body: { capture_id: cap.id, stage: 'INQUIRY', amount: '10.00' } })).data.dispute;
  assert.equal(inq.dispute_life_cycle_stage, 'INQUIRY');
  const ev = await call('POST', `/v1/customer/disputes/${inq.dispute_id}/provide-evidence`, { token: t, body: { evidences: [{ evidence_type: 'OTHER', notes: 'shipped' }] } });
  assert.equal(ev.status, 200);
  assert.equal((await call('GET', `/v1/customer/disputes/${inq.dispute_id}`, { token: t })).data.status, 'UNDER_REVIEW');
  const acc = await call('POST', `/v1/customer/disputes/${inq.dispute_id}/accept-claim`, { token: t, body: { note: 'accepted' } });
  assert.equal(acc.status, 200);
  const got = await call('GET', `/v1/customer/disputes/${inq.dispute_id}`, { token: t });
  assert.equal(got.data.dispute_outcome.outcome_code, 'ACCEPTED');
});

test('争议资金：冻结 T1110 为 P、卖家胜释放（HOLD_RELEASED）、买家胜扣回 T1106 + 争议费 T0114；按收款号查争议', async () => {
  const t = await token();
  const start = new Date(Date.now() - 60000).toISOString();
  const settle = async (outcome) => {
    const o = await newOrder(t, '30.00');
    await call('POST', `/_mock/orders/${o.id}/approve`);
    const cap = (await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, body: {} })).data.purchase_units[0].payments.captures[0];
    const d = (await call('POST', '/_mock/disputes', { body: { capture_id: cap.id, stage: 'CHARGEBACK' } })).data.dispute;
    assert.deepEqual(d.fund_movements.map((f) => f.reason), ['HOLD_PLACED']);
    const r = (await call('POST', `/_mock/disputes/${d.dispute_id}/advance?outcome=${outcome}`)).data.dispute;
    return { cap, r };
  };
  const won = await settle('RESOLVED_SELLER_FAVOUR');
  assert.deepEqual(won.r.fund_movements.map((f) => `${f.party}:${f.type}:${f.reason}`), ['SELLER:DEBIT:HOLD_PLACED', 'SELLER:CREDIT:HOLD_RELEASED']);
  const lost = await settle('RESOLVED_BUYER_FAVOUR');
  assert.deepEqual(lost.r.fund_movements.map((f) => `${f.party}:${f.reason}`), ['SELLER:HOLD_PLACED', 'BUYER:DISPUTE_SETTLEMENT', 'SELLER:DISPUTE_SETTLEMENT', 'SELLER:DISPUTE_FEE']);

  const end = new Date(Date.now() + 60000).toISOString();
  const rows = (await call('GET', `/v1/reporting/transactions?start_date=${encodeURIComponent(start)}&end_date=${encodeURIComponent(end)}&fields=all&page_size=500`, { token: t })).data.transaction_details.map((x) => x.transaction_info);
  const of = (cap) => rows.filter((x) => x.paypal_reference_id === cap.id).map((x) => `${x.transaction_event_code}:${x.transaction_status}`);
  assert.deepEqual(of(won.cap).sort(), ['T1110:P', 'T1111:D']);
  assert.deepEqual(of(lost.cap).sort(), ['T0114:S', 'T1106:S', 'T1110:P', 'T1111:D']);

  const list = await call('GET', `/v1/customer/disputes?disputed_transaction_id=${lost.cap.id}`, { token: t });
  assert.equal(list.status, 200);
  assert.deepEqual(list.data.items.map((x) => x.dispute_id), [lost.r.dispute_id]);
});

test('Transaction Search：收款 T0006（手续费为负）、退款 T1107、争议冻结 T1110、提现 T0400；日期范围校验', async () => {
  const t = await token();
  await call('POST', '/_mock/payouts?amount=25.00');
  const start = new Date(Date.now() - 3600000).toISOString();
  const end = new Date(Date.now() + 3600000).toISOString();
  const r = await call('GET', `/v1/reporting/transactions?start_date=${encodeURIComponent(start)}&end_date=${encodeURIComponent(end)}&fields=all&page_size=500`, { token: t });
  assert.equal(r.status, 200);
  const codes = new Set(r.data.transaction_details.map((x) => x.transaction_info.transaction_event_code));
  for (const c of ['T0006', 'T1107', 'T1110', 'T0400']) assert.ok(codes.has(c), `missing ${c}`);
  const charge = r.data.transaction_details.find((x) => x.transaction_info.transaction_event_code === 'T0006').transaction_info;
  assert.ok(charge.fee_amount.value.startsWith('-'));
  const refund = r.data.transaction_details.find((x) => x.transaction_info.transaction_event_code === 'T1107').transaction_info;
  assert.ok(refund.transaction_amount.value.startsWith('-'));
  assert.ok(refund.paypal_reference_id);
  const tooLong = await call('GET', `/v1/reporting/transactions?start_date=2026-01-01T00:00:00Z&end_date=2026-03-01T00:00:00Z`, { token: t });
  assert.equal(tooLong.status, 400);
});

test('模拟批准页：GET /checkoutnow 渲染，POST 批准后页面向 opener 发 postMessage', async () => {
  const t = await token();
  const o = await newOrder(t, '8.00');
  const page = await call('GET', `/checkoutnow?token=${o.id}`);
  assert.equal(page.status, 200);
  assert.match(page.type, /text\/html/);
  assert.match(page.data, /\$8\.00 USD/);
  const res = await fetch(`${base}/checkoutnow/${o.id}/approve`, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: 'outcome=approve' });
  const html = await res.text();
  assert.match(html, /postMessage/);
  assert.match(html, new RegExp(o.id));
  assert.equal((await call('GET', `/v2/checkout/orders/${o.id}`, { token: t })).data.status, 'APPROVED');
});

test('authorize（预留的授权后扣款）与 token 失效', async () => {
  const t = await token();
  const o = await newOrder(t, '9.00', { intent: 'AUTHORIZE' });
  await call('POST', `/_mock/orders/${o.id}/approve`);
  const wrong = await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, body: {} });
  assert.equal(wrong.data.details[0].issue, 'ACTION_DOES_NOT_MATCH_INTENT');
  const a = await call('POST', `/v2/checkout/orders/${o.id}/authorize`, { token: t, body: {} });
  assert.equal(a.status, 201);
  assert.equal(a.data.purchase_units[0].payments.authorizations[0].status, 'CREATED');
  await call('POST', '/_mock/oauth/expire-tokens');
  assert.equal((await call('GET', `/v2/checkout/orders/${o.id}`, { token: t })).status, 401);
});

test('手续费公式', () => {
  assert.equal(paypalFeeCents(10000), 398);
  assert.equal(paypalFeeCents(1999), 119); // 69.77 → 70 + 49
});

// ---------- 状态落盘（UAT E19）：重启后订单、capture、退款、交易明细与幂等仍在 ----------

async function withMock(stateFile, fn) {
  const m = createMockServer({ clientId: 'mock-client', clientSecret: 'mock-secret', webhookId: WEBHOOK_ID, stateFile, log: () => {} });
  const port = await listen(m.server);
  const prev = base;
  base = `http://127.0.0.1:${port}`;
  try {
    return await fn(m);
  } finally {
    await m.close();
    base = prev;
  }
}

test('状态落盘：capture 后重启，同一文件起新实例，退款仍可做且订单里的 capture 跟着变；交易明细与 PayPal-Request-Id 幂等保留', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'paypal-mock-state-'));
  const file = join(dir, 'state.json');
  try {
    const first = await withMock(file, async () => {
      const t = await token();
      const o = await newOrder(t, '100.00', { requestId: 'persist-create-1' });
      await call('POST', `/_mock/orders/${o.id}/approve`);
      const cap = (await call('POST', `/v2/checkout/orders/${o.id}/capture`, { token: t, body: {} })).data.purchase_units[0].payments.captures[0];
      return { t, orderId: o.id, captureId: cap.id };
    });
    assert.ok(existsSync(file), '关闭时落盘');
    assert.deepEqual(readdirSync(dir).filter((f) => f.includes('.tmp-')), [], '不留临时文件');

    await withMock(file, async () => {
      // token 也落盘：重启前取到的 token 仍可用
      const again = await newOrder(first.t, '100.00', { requestId: 'persist-create-1' });
      assert.equal(again.id, first.orderId, '幂等记录重启后仍命中');
      const rf = await call('POST', `/v2/payments/captures/${first.captureId}/refund`, { token: first.t, body: {} });
      assert.equal(rf.status, 201, JSON.stringify(rf.data));
      const got = await call('GET', `/v2/checkout/orders/${first.orderId}`, { token: first.t });
      assert.equal(got.data.purchase_units[0].payments.captures[0].status, 'REFUNDED', '订单里的 capture 与 Map 是同一对象');
      const start = new Date(Date.now() - 3600000).toISOString();
      const end = new Date(Date.now() + 3600000).toISOString();
      const r = await call('GET', `/v1/reporting/transactions?start_date=${encodeURIComponent(start)}&end_date=${encodeURIComponent(end)}&page_size=500`, { token: first.t });
      const ids = r.data.transaction_details.map((x) => `${x.transaction_info.transaction_event_code}:${x.transaction_info.transaction_id}`);
      assert.ok(ids.includes(`T0006:${first.captureId}`), '重启前的收款明细仍在');
      assert.ok(r.data.transaction_details.some((x) => x.transaction_info.transaction_event_code === 'T1107'), '重启后的退款明细');
    });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('状态文件损坏：改名留存并以空状态启动，不崩溃', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'paypal-mock-state-'));
  const file = join(dir, 'state.json');
  try {
    writeFileSync(file, '{"orders": [[');
    await withMock(file, async (m) => {
      assert.equal(m.state.orders.size, 0);
      assert.ok(readdirSync(dir).some((f) => f.startsWith('state.json.corrupt-')), '坏文件改名留存');
      const h = await call('GET', '/_mock/health');
      assert.equal(h.status, 200);
    });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('不配置状态文件时只在内存（flush 不写盘）', () => {
  const m = createMockServer({ stateFile: '', log: () => {} });
  assert.equal(m.config.stateFile, '');
  m.flush();
});
