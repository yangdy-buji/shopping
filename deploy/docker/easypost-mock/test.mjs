// easypost-mock 的接口与签名测试（node:test，无第三方依赖）：node --test deploy/docker/easypost-mock/
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { createHmac } from 'node:crypto';
import { createMockServer, signWebhook } from './server.mjs';

// 低熵测试密钥；含预组合字符 é，验证签名前对密钥做了 NFKD 规范化
const SECRET = 'test-secret-é';
const received = [];
let receiver;
let receiverStatus = 200;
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
      res.writeHead(receiverStatus).end();
    });
  });
  const rport = await listen(receiver);
  mock = createMockServer({
    webhookUrl: `http://127.0.0.1:${rport}/webhooks/logistics/easypost`,
    webhookSecret: SECRET,
    autoAdvanceSeconds: 0,
    log: () => {},
  });
  const port = await listen(mock.server);
  base = `http://127.0.0.1:${port}`;
});

after(async () => {
  await mock.close();
  await new Promise((r) => receiver.close(r));
});

const AUTH = 'Basic ' + Buffer.from('mock_easypost_key:').toString('base64');

async function api(method, path, body, { auth = AUTH, form = false } = {}) {
  const headers = {};
  if (auth) headers.Authorization = auth;
  let payload;
  if (body !== undefined) {
    if (form) {
      headers['Content-Type'] = 'application/x-www-form-urlencoded';
      payload = body;
    } else {
      headers['Content-Type'] = 'application/json';
      payload = JSON.stringify(body);
    }
  }
  const res = await fetch(base + path, { method, headers, body: payload });
  const type = res.headers.get('content-type') || '';
  const data = type.includes('json') ? await res.json() : Buffer.from(await res.arrayBuffer());
  return { status: res.status, data, type };
}

const FROM = { name: 'Yuanyuan Warehouse', street1: '417 Montgomery St', city: 'San Francisco', state: 'CA', zip: '94104', country: 'US' };
const TO = { name: 'Test Buyer', street1: '179 N Harbor Dr', city: 'Redondo Beach', state: 'CA', zip: '90277', country: 'US' };

async function newShipment(overrides = {}) {
  const { status, data } = await api('POST', '/v2/shipments', {
    shipment: { to_address: TO, from_address: FROM, parcel: { length: 10, width: 8, height: 4, weight: 20 }, ...overrides },
  });
  assert.equal(status, 201, JSON.stringify(data));
  return data;
}

async function buy(shipment, service = 'GroundAdvantage') {
  const rate = shipment.rates.find((r) => r.service === service);
  return api('POST', `/v2/shipments/${shipment.id}/buy`, { rate: { id: rate.id } });
}

function waitFor(pred, ms = 2000) {
  const start = Date.now();
  return new Promise((resolve, reject) => {
    const tick = () => {
      const hit = received.find(pred);
      if (hit) return resolve(hit);
      if (Date.now() - start > ms) return reject(new Error('webhook not received'));
      setTimeout(tick, 10);
    };
    tick();
  });
}

// ---------- 鉴权与健康检查 ----------

test('health check needs no auth', async () => {
  const { status, data } = await api('GET', '/_mock/health', undefined, { auth: null });
  assert.equal(status, 200);
  assert.equal(data.status, 'ok');
});

test('missing or empty API key returns 401 in EasyPost error shape', async () => {
  for (const auth of [null, 'Basic ' + Buffer.from(':').toString('base64')]) {
    const { status, data } = await api('POST', '/v2/addresses', { address: TO }, { auth });
    assert.equal(status, 401);
    assert.equal(data.error.code, 'UNAUTHORIZED');
    assert.ok(Array.isArray(data.error.errors));
  }
});

test('unknown objects return 404 NOT_FOUND', async () => {
  const { status, data } = await api('GET', '/v2/shipments/shp_doesnotexist');
  assert.equal(status, 404);
  assert.equal(data.error.code, 'NOT_FOUND');
});

// ---------- 地址 ----------

test('address verify (shape used by EasyPostAddressVerifier) succeeds and normalizes', async () => {
  const { status, data } = await api('POST', '/v2/addresses', { address: TO, verify: ['delivery'] });
  assert.equal(status, 201);
  assert.match(data.id, /^adr_[0-9a-f]{32}$/);
  assert.equal(data.object, 'Address');
  assert.equal(data.verifications.delivery.success, true);
  assert.equal(data.street1, '179 N HARBOR DR');
  assert.equal(data.zip, '90277');
  assert.equal(data.residential, true);
  const got = await api('GET', `/v2/addresses/${data.id}`);
  assert.equal(got.data.id, data.id);
});

test('zip 00000 fails verification with 2xx; verify_strict returns 422', async () => {
  const bad = { ...TO, zip: '00000' };
  const soft = await api('POST', '/v2/addresses', { address: bad, verify: ['delivery'] });
  assert.equal(soft.status, 201);
  assert.equal(soft.data.verifications.delivery.success, false);
  assert.equal(soft.data.verifications.delivery.errors[0].code, 'E.ADDRESS.NOT_FOUND');
  assert.equal(soft.data.verifications.delivery.errors[0].message, 'Address not found');

  const strict = await api('POST', '/v2/addresses', { address: bad, verify_strict: ['delivery'] });
  assert.equal(strict.status, 422);
  assert.equal(strict.data.error.code, 'ADDRESS.VERIFY.FAILURE');

  const cav = await api('POST', '/v2/addresses/create_and_verify', { address: bad });
  assert.equal(cav.status, 422);
});

test('form-urlencoded bodies are accepted (address[zip], verify[]=delivery)', async () => {
  const body = 'address[street1]=1+Main+St&address[city]=Austin&address[state]=TX&address[zip]=78701&verify[]=delivery';
  const { status, data } = await api('POST', '/v2/addresses', body, { form: true });
  assert.equal(status, 201);
  assert.equal(data.city, 'AUSTIN');
  assert.equal(data.verifications.delivery.success, true);
});

// ---------- Shipment 与面单 ----------

test('create shipment returns string-valued rates for USPS GroundAdvantage / Priority and UPS Ground', async () => {
  const s = await newShipment();
  assert.match(s.id, /^shp_[0-9a-f]{32}$/);
  assert.equal(s.object, 'Shipment');
  assert.match(s.parcel.id, /^prcl_/);
  assert.match(s.to_address.id, /^adr_/);
  assert.equal(s.postage_label, null);
  assert.equal(s.tracking_code, null);
  const byService = Object.fromEntries(s.rates.map((r) => [`${r.carrier} ${r.service}`, r]));
  assert.deepEqual(Object.keys(byService).sort(), ['UPS Ground', 'USPS GroundAdvantage', 'USPS Priority']);
  // 20 oz → 计费 2 磅：450 + 60×2、850 + 110×2、1100 + 35×2（美分）
  assert.equal(byService['USPS GroundAdvantage'].rate, '5.70');
  assert.equal(byService['USPS Priority'].rate, '10.70');
  assert.equal(byService['UPS Ground'].rate, '11.70');
  for (const r of s.rates) {
    assert.match(r.id, /^rate_/);
    assert.equal(typeof r.rate, 'string');
    assert.equal(r.currency, 'USD');
    assert.equal(r.shipment_id, s.id);
    assert.match(r.carrier_account_id, /^ca_/);
  }
});

test('over 70 lb only UPS is offered; over 150 lb no rates with messages', async () => {
  const heavy = await newShipment({ parcel: { weight: 1200 } });
  assert.deepEqual(heavy.rates.map((r) => r.carrier), ['UPS']);
  const huge = await newShipment({ parcel: { weight: 2500 } });
  assert.equal(huge.rates.length, 0);
  assert.equal(huge.messages.length, 2);
});

test('predictable shipment creation failures return 422', async () => {
  const zero = await api('POST', '/v2/shipments', { shipment: { to_address: TO, from_address: FROM, parcel: { weight: 0 } } });
  assert.equal(zero.status, 422);
  assert.equal(zero.data.error.code, 'PARCEL.PARAMETERS.INVALID');
  const zip = await api('POST', '/v2/shipments', { shipment: { to_address: { ...TO, zip: '00422' }, from_address: FROM, parcel: { weight: 10 } } });
  assert.equal(zip.status, 422);
  assert.equal(zip.data.error.code, 'SHIPMENT.INVALID');
  const noTo = await api('POST', '/v2/shipments', { shipment: { from_address: FROM, parcel: { weight: 10 } } });
  assert.equal(noTo.status, 422);
});

test('buy returns tracking_code, PDF label, selected_rate and tracker; GET reflects it', async () => {
  const s = await newShipment();
  const { status, data } = await buy(s);
  assert.equal(status, 200);
  assert.match(data.tracking_code, /^9400\d{18}$/);
  assert.equal(data.selected_rate.service, 'GroundAdvantage');
  assert.match(data.postage_label.id, /^pl_/);
  assert.equal(data.postage_label.object, 'PostageLabel');
  assert.equal(data.postage_label.label_url, `${base}/labels/${data.postage_label.id}.pdf`);
  assert.match(data.tracker.id, /^trk_/);
  assert.equal(data.tracker.status, 'pre_transit');
  assert.equal(data.tracker.tracking_code, data.tracking_code);
  assert.equal(data.tracker.shipment_id, s.id);

  const got = await api('GET', `/v2/shipments/${s.id}`);
  assert.equal(got.data.tracking_code, data.tracking_code);

  const label = await fetch(data.postage_label.label_url);
  assert.equal(label.status, 200);
  assert.equal(label.headers.get('content-type'), 'application/pdf');
  const pdf = Buffer.from(await label.arrayBuffer()).toString('latin1');
  assert.ok(pdf.startsWith('%PDF-1.4'));
  assert.ok(pdf.trimEnd().endsWith('%%EOF'));
  assert.ok(pdf.includes(data.tracking_code));
  // xref 偏移正确：startxref 指向 "xref"，每个对象偏移处为 "n 0 obj"
  const startxref = Number(pdf.match(/startxref\n(\d+)/)[1]);
  assert.equal(pdf.slice(startxref, startxref + 4), 'xref');
  const offsets = [...pdf.matchAll(/^(\d{10}) 00000 n $/gm)].map((x) => Number(x[1]));
  offsets.forEach((off, i) => assert.ok(pdf.slice(off).startsWith(`${i + 1} 0 obj`)));

  const ups = await buy(await newShipment(), 'Ground');
  assert.match(ups.data.tracking_code, /^1Z/);
});

test('buy errors: rate not on shipment, already purchased, predictable postage and payment failures', async () => {
  const s = await newShipment();
  const wrong = await api('POST', `/v2/shipments/${s.id}/buy`, { rate: { id: 'rate_nope' } });
  assert.equal(wrong.status, 422);
  assert.equal(wrong.data.error.code, 'SHIPMENT.MISSING_RATE');
  assert.equal((await buy(s)).status, 200);
  const again = await buy(s);
  assert.equal(again.status, 422);
  assert.equal(again.data.error.code, 'SHIPMENT.POSTAGE.EXISTS');

  const byWeight = await buy(await newShipment({ parcel: { weight: 666 } }));
  assert.equal(byWeight.status, 422);
  assert.equal(byWeight.data.error.code, 'SHIPMENT.POSTAGE.FAILURE');
  const byZip = await buy(await newShipment({ to_address: { ...TO, zip: '00666' } }));
  assert.equal(byZip.status, 422);
  assert.equal(byZip.data.error.code, 'SHIPMENT.POSTAGE.FAILURE');
  const funds = await buy(await newShipment({ to_address: { ...TO, zip: '00402' } }));
  assert.equal(funds.status, 402);
  assert.equal(funds.data.error.code, 'PAYMENT_REQUIRED');
});

test('one-call buy with carrier + service on create', async () => {
  const s = await newShipment({ carrier: 'USPS', service: 'Priority' });
  assert.equal(s.selected_rate.service, 'Priority');
  assert.ok(s.tracking_code);
});

test('return label: is_return flag kept, label swaps sender and recipient', async () => {
  const s = await newShipment({ is_return: true });
  assert.equal(s.is_return, true);
  const { data } = await buy(s);
  assert.equal(data.is_return, true);
  assert.equal(data.tracker.is_return, true);
  const pdf = Buffer.from(await (await fetch(data.postage_label.label_url)).arrayBuffer()).toString('latin1');
  assert.ok(pdf.includes('\\(RETURN\\)')); // PDF 字符串里括号已转义
  // 退货面单的收件人是原发件仓库
  assert.ok(pdf.indexOf('SHIP TO:') < pdf.indexOf('Yuanyuan Warehouse'));
});

test('delivered location is the shipment destination (return labels: original from_address); transit stays at origin', async () => {
  const fwd = (await buy(await newShipment())).data;
  await api('POST', `/_mock/trackers/${fwd.tracking_code}/advance?status=in_transit`);
  const done = (await api('POST', `/_mock/trackers/${fwd.tracking_code}/advance?status=delivered`)).data.tracker;
  const [pre, transit, delivered] = done.tracking_details;
  assert.equal(pre.tracking_location.zip, '94107');
  assert.equal(transit.tracking_location.zip, '94107');
  assert.equal(delivered.tracking_location.zip, TO.zip);
  assert.equal(delivered.tracking_location.city, 'REDONDO BEACH');
  assert.equal('_dest' in done, false);

  const ret = (await buy(await newShipment({ is_return: true }))).data;
  const back = (await api('POST', `/_mock/trackers/${ret.tracking_code}/advance?status=delivered`)).data.tracker;
  assert.equal(back.tracking_details.at(-1).tracking_location.zip, FROM.zip);

  const own = (await api('POST', '/v2/trackers', { tracker: { tracking_code: '9400000000000000999999' } })).data;
  const ownDone = (await api('POST', `/_mock/trackers/${own.tracking_code}/advance?status=delivered`)).data.tracker;
  assert.equal(ownDone.tracking_details.at(-1).tracking_location.zip, '94107');
});

test('refund (void): submitted before scan, then duplicate refused; scanned labels are rejected', async () => {
  const s = await newShipment();
  await api('POST', `/v2/shipments/${s.id}/refund`, {}).then(({ status, data }) => {
    assert.equal(status, 422);
    assert.equal(data.error.code, 'SHIPMENT.POSTAGE.REQUIRED');
  });
  await buy(s);
  const r1 = await api('POST', `/v2/shipments/${s.id}/refund`, {});
  assert.equal(r1.status, 200);
  assert.equal(r1.data.refund_status, 'submitted');
  const r2 = await api('POST', `/v2/shipments/${s.id}/refund`, {});
  assert.equal(r2.data.error.code, 'SHIPMENT.REFUND.UNAVAILABLE');

  received.length = 0;
  const done = await api('POST', `/_mock/shipments/${s.id}/refund?status=refunded`);
  assert.equal(done.data.shipment.refund_status, 'refunded');
  assert.equal(done.data.webhook.delivered, true);
  const evt = JSON.parse((await waitFor((x) => JSON.parse(x.raw).description === 'refund.successful')).raw);
  assert.match(evt.result.id, /^rfnd_/);
  assert.equal(evt.result.shipment_id, s.id);

  const scanned = await newShipment();
  const bought = await buy(scanned);
  await api('POST', `/_mock/trackers/${bought.data.tracking_code}/advance?status=in_transit`);
  const rej = await api('POST', `/v2/shipments/${scanned.id}/refund`, {});
  assert.equal(rej.data.refund_status, 'rejected');
});

// ---------- Tracker 与 webhook ----------

test('trackers: create, dedupe by tracking_code, EasyPost test codes, retrieve', async () => {
  const created = await api('POST', '/v2/trackers', { tracker: { tracking_code: '1ZBUYERRETURN0001', carrier: 'UPS' } });
  assert.equal(created.status, 201);
  assert.match(created.data.id, /^trk_/);
  assert.equal(created.data.status, 'pre_transit');
  assert.equal(created.data.carrier, 'UPS');
  const dup = await api('POST', '/v2/trackers', { tracker: { tracking_code: '1ZBUYERRETURN0001', carrier: 'UPS' } });
  assert.equal(dup.data.id, created.data.id);
  const got = await api('GET', `/v2/trackers/${created.data.id}`);
  assert.equal(got.data.tracking_code, '1ZBUYERRETURN0001');
  const ez = await api('POST', '/v2/trackers', { tracker: { tracking_code: 'EZ4000000004' } });
  assert.equal(ez.data.status, 'delivered');
  const missing = await api('POST', '/v2/trackers', { tracker: {} });
  assert.equal(missing.status, 422);
  assert.equal(missing.data.error.code, 'TRACKER.INVALID_PARAMS');
  const nf = await api('GET', '/v2/trackers/trk_nope');
  assert.equal(nf.data.error.code, 'TRACKER.NOT_FOUND');
});

test('advance posts a signed tracker.updated Event; signature matches EasyPost validate_webhook algorithm', async () => {
  const { data } = await buy(await newShipment());
  const code = data.tracking_code;
  // 买面单时异步投递 tracker.created
  await waitFor((x) => {
    const e = JSON.parse(x.raw);
    return e.description === 'tracker.created' && e.result.tracking_code === code;
  });
  received.length = 0;

  const adv = await api('POST', `/_mock/trackers/${code}/advance?status=in_transit`);
  assert.equal(adv.status, 200);
  assert.equal(adv.data.tracker.status, 'in_transit');
  assert.equal(adv.data.webhook.delivered, true);
  assert.equal(adv.data.webhook.status_code, 200);

  assert.equal(received.length, 1);
  const { headers, raw, url } = received[0];
  assert.equal(url, '/webhooks/logistics/easypost');
  // 独立复算：HMAC-SHA256(NFKD(secret), 原始请求体)，"hmac-sha256-hex=" + 十六进制
  const nfkdKey = Buffer.from(SECRET.normalize('NFKD'), 'utf8');
  const expected = 'hmac-sha256-hex=' + createHmac('sha256', nfkdKey).update(raw).digest('hex');
  assert.equal(headers['x-hmac-signature'], expected);
  assert.equal(signWebhook(SECRET, raw), expected);
  // 未做 NFKD（预组合字符 é）时签名不同，证明规范化确实生效
  const nfcKey = Buffer.from(SECRET.normalize('NFC'), 'utf8');
  assert.notEqual(headers['x-hmac-signature'], 'hmac-sha256-hex=' + createHmac('sha256', nfcKey).update(raw).digest('hex'));

  const evt = JSON.parse(raw);
  assert.match(evt.id, /^evt_/);
  assert.equal(evt.object, 'Event');
  assert.equal(evt.mode, 'test');
  assert.equal(evt.description, 'tracker.updated');
  assert.deepEqual(evt.previous_attributes, { status: 'pre_transit' });
  assert.equal(evt.result.object, 'Tracker');
  assert.equal(evt.result.status, 'in_transit');
  assert.equal(evt.result.tracking_details.length, 2);
});

test('advance through all statuses keeps tracking_details datetimes strictly increasing', async () => {
  const { data } = await buy(await newShipment());
  const code = data.tracking_code;
  for (const status of ['in_transit', 'in_transit', 'out_for_delivery', 'available_for_pickup', 'failure', 'error', 'cancelled', 'unknown', 'return_to_sender', 'delivered']) {
    const r = await api('POST', `/_mock/trackers/${code}/advance?status=${status}`);
    assert.equal(r.status, 200);
    assert.equal(r.data.tracker.status, status);
  }
  const t = (await api('GET', `/v2/trackers/${data.tracker.id}`)).data;
  const times = t.tracking_details.map((d) => Date.parse(d.datetime));
  for (let i = 1; i < times.length; i++) assert.ok(times[i] > times[i - 1], `detail ${i} not after ${i - 1}`);
  assert.equal(t.signed_by, 'MOCK RECIPIENT');

  const bad = await api('POST', `/_mock/trackers/${code}/advance?status=teleported`);
  assert.equal(bad.status, 400);
  const nf = await api('POST', '/_mock/trackers/NOPE/advance?status=delivered');
  assert.equal(nf.status, 404);
});

test('advance accepts an optional status_detail and message (return-to-sender reasons)', async () => {
  const { data } = await buy(await newShipment());
  const code = data.tracking_code;
  const q = new URLSearchParams({
    status: 'return_to_sender',
    status_detail: 'address_correction',
    message: 'Return to Sender - Insufficient Address',
  });
  const r = await api('POST', `/_mock/trackers/${code}/advance?${q}`);
  assert.equal(r.status, 200);
  assert.equal(r.data.tracker.status, 'return_to_sender');
  assert.equal(r.data.tracker.status_detail, 'address_correction');
  const last = r.data.tracker.tracking_details.at(-1);
  assert.equal(last.status_detail, 'address_correction');
  assert.equal(last.message, 'Return to Sender - Insufficient Address');
  assert.equal(last.description, 'Return to Sender - Insufficient Address');

  // 不传时沿用默认文字；非法的 status_detail 返回 400
  const { data: other } = await buy(await newShipment());
  const d = (await api('POST', `/_mock/trackers/${other.tracking_code}/advance?status=return_to_sender`)).data.tracker;
  assert.equal(d.status_detail, 'return');
  assert.equal(d.tracking_details.at(-1).message, 'Delivery Attempted - Returning to Sender');
  const bad = await api('POST', `/_mock/trackers/${other.tracking_code}/advance?status=in_transit&status_detail=Bad%20Value`);
  assert.equal(bad.status, 400);
  const long = await api('POST', `/_mock/trackers/${other.tracking_code}/advance?status=in_transit&message=${'x'.repeat(600)}`);
  assert.equal(long.status, 400);
});

test('webhook failures are reported, not raised', async () => {
  const { data } = await buy(await newShipment());
  receiverStatus = 500;
  try {
    const r = await api('POST', `/_mock/trackers/${data.tracking_code}/advance?status=in_transit`);
    assert.equal(r.status, 200);
    assert.equal(r.data.webhook.delivered, false);
    assert.equal(r.data.webhook.status_code, 500);
  } finally {
    receiverStatus = 200;
  }
  const log = await api('GET', '/_mock/webhooks');
  assert.ok(log.data.deliveries.length > 0);
});

test('without webhook URL only state is updated; unsigned when no secret', async () => {
  const local = createMockServer({ webhookUrl: '', webhookSecret: '', log: () => {} });
  const port = await listen(local.server);
  try {
    const call = (method, path, body) =>
      fetch(`http://127.0.0.1:${port}${path}`, {
        method,
        headers: { Authorization: AUTH, 'Content-Type': 'application/json' },
        body: body && JSON.stringify(body),
      }).then((r) => r.json());
    const s = await call('POST', '/v2/shipments', { shipment: { to_address: TO, from_address: FROM, parcel: { weight: 8 } } });
    const bought = await call('POST', `/v2/shipments/${s.id}/buy`, { rate: { id: s.rates[0].id } });
    const adv = await call('POST', `/_mock/trackers/${bought.tracking_code}/advance?status=delivered`);
    assert.equal(adv.tracker.status, 'delivered');
    assert.equal(adv.webhook.delivered, false);
  } finally {
    await local.close();
  }
});

test('auto-advance mode walks pre_transit → in_transit → delivered and posts events', async () => {
  const got = [];
  const sink = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      got.push(JSON.parse(Buffer.concat(chunks)));
      res.writeHead(200).end();
    });
  });
  const sport = await listen(sink);
  const auto = createMockServer({ webhookUrl: `http://127.0.0.1:${sport}/`, webhookSecret: 'x', autoAdvanceSeconds: 0.05, log: () => {} });
  const port = await listen(auto.server);
  try {
    const call = (method, path, body) =>
      fetch(`http://127.0.0.1:${port}${path}`, {
        method,
        headers: { Authorization: AUTH, 'Content-Type': 'application/json' },
        body: body && JSON.stringify(body),
      }).then((r) => r.json());
    const s = await call('POST', '/v2/shipments', { shipment: { to_address: TO, from_address: FROM, parcel: { weight: 8 } } });
    const bought = await call('POST', `/v2/shipments/${s.id}/buy`, { rate: { id: s.rates[0].id } });
    const deadline = Date.now() + 3000;
    while (Date.now() < deadline && !got.some((e) => e.result.status === 'delivered')) await new Promise((r) => setTimeout(r, 20));
    const statuses = got.filter((e) => e.result.tracking_code === bought.tracking_code).map((e) => `${e.description}:${e.result.status}`);
    assert.deepEqual(statuses, ['tracker.created:pre_transit', 'tracker.updated:in_transit', 'tracker.updated:delivered']);
  } finally {
    await auto.close();
    await new Promise((r) => sink.close(r));
  }
});
