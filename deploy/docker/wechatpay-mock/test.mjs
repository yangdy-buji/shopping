import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { createDecipheriv, createHash, generateKeyPairSync, randomBytes } from 'node:crypto';
import { createMockServer, rsaSign, rsaVerify, publicKeyOf, privateKeyOf, AUTH_SCHEMA } from './server.mjs';

// 密钥运行时生成（不入库 PEM）；以单行 Base64 DER 传给模拟服务，与部署脚本一致
const der = (k, type) => k.export({ type, format: 'der' }).toString('base64');
const merchant = generateKeyPairSync('rsa', { modulusLength: 2048 });
const platform = generateKeyPairSync('rsa', { modulusLength: 2048 });
const MCHID = '1900000001';
const APPID = 'wxmockappid0001';
const API_V3_KEY = randomBytes(16).toString('hex'); // 32 字节
const SERIAL = 'PUB_KEY_ID_0119000000012026';
let server;
let base;
let receiver;
const received = [];

function decrypt(resource) {
  const buf = Buffer.from(resource.ciphertext, 'base64');
  const d = createDecipheriv('aes-256-gcm', Buffer.from(API_V3_KEY, 'utf8'), Buffer.from(resource.nonce, 'utf8'), { authTagLength: 16 });
  d.setAAD(Buffer.from(resource.associated_data, 'utf8'));
  d.setAuthTag(buf.subarray(buf.length - 16));
  return JSON.parse(Buffer.concat([d.update(buf.subarray(0, buf.length - 16)), d.final()]).toString('utf8'));
}

function verifyPlatform(headers, body) {
  const msg = `${headers.get('wechatpay-timestamp')}\n${headers.get('wechatpay-nonce')}\n${body}\n`;
  return headers.get('wechatpay-serial') === SERIAL && rsaVerify(platform.publicKey, msg, headers.get('wechatpay-signature'));
}

/** 按接入包的方式签名调用 APIv3。 */
async function call(method, pathAndQuery, body, { key = merchant.privateKey } = {}) {
  const text = body === undefined ? '' : JSON.stringify(body);
  const ts = String(Math.floor(Date.now() / 1000));
  const nonce = randomBytes(16).toString('hex');
  const sig = rsaSign(key, `${method}\n${pathAndQuery}\n${ts}\n${nonce}\n${text}\n`);
  const res = await fetch(base + pathAndQuery, {
    method,
    headers: {
      Authorization: `${AUTH_SCHEMA} mchid="${MCHID}",nonce_str="${nonce}",signature="${sig}",timestamp="${ts}",serial_no="MERCHANTSERIAL"`,
      'Content-Type': 'application/json',
      Accept: 'application/json',
    },
    body: method === 'GET' ? undefined : text,
  });
  const out = await res.text();
  return { status: res.status, headers: res.headers, text: out, json: out ? JSON.parse(out.startsWith('{') ? out : 'null') : null };
}

const ctl = async (method, path, body) => {
  const res = await fetch(base + path, { method, headers: { 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
  return { status: res.status, json: await res.json() };
};

const waitFor = async (pred, ms = 3000) => {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    if (pred()) return;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error('timeout');
};

before(async () => {
  // 回调接收端：按接入包的方式验平台签名并解密
  receiver = http.createServer(async (req, res) => {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const body = Buffer.concat(chunks).toString('utf8');
    const headers = new Headers(Object.entries(req.headers).map(([k, v]) => [k, String(v)]));
    const n = JSON.parse(body);
    received.push({ ok: verifyPlatform(headers, body), event: n.event_type, plain: decrypt(n.resource) });
    res.writeHead(204);
    res.end();
  });
  await new Promise((r) => receiver.listen(0, '127.0.0.1', r));
  server = createMockServer({
    log: () => {},
    mchid: MCHID,
    merchantPublicKey: der(merchant.publicKey, 'spki'),
    platformPrivateKey: der(platform.privateKey, 'pkcs8'),
    publicKeyId: SERIAL,
    apiV3Key: API_V3_KEY,
    mpAppId: APPID,
    mpAppSecret: 'mock-secret',
    refundDelayMs: 50,
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  base = `http://127.0.0.1:${server.address().port}`;
});

after(async () => {
  await new Promise((r) => server.close(r));
  await new Promise((r) => receiver.close(r));
});

const notifyUrl = () => `http://127.0.0.1:${receiver.address().port}/webhooks/payment/wechatpay/wechatpay-main`;
const order = (no, extra = {}) => ({ appid: APPID, mchid: MCHID, description: '测试商品', out_trade_no: no, notify_url: notifyUrl(), amount: { total: 10, currency: 'CNY' }, ...extra });

test('单行 Base64 DER 与 PEM 两种密钥写法都能读', () => {
  const pem = merchant.privateKey.export({ type: 'pkcs8', format: 'pem' });
  const sig = rsaSign(privateKeyOf(pem), 'x');
  assert.ok(rsaVerify(publicKeyOf(der(merchant.publicKey, 'spki')), 'x', sig));
});

test('请求签名不对回 401 SIGN_ERROR，应答带平台签名', async () => {
  const other = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const bad = await call('POST', '/v3/pay/transactions/native', order('BADSIG0001'), { key: other.privateKey });
  assert.equal(bad.status, 401);
  assert.equal(bad.json.code, 'SIGN_ERROR');
  const ok = await call('POST', '/v3/pay/transactions/native', order('SIGNOK0001'));
  assert.equal(ok.status, 200);
  assert.match(ok.json.code_url, /^weixin:\/\/wxpay\/bizpayurl/);
  assert.ok(verifyPlatform(ok.headers, ok.text));
});

test('Native 下单 → 模拟付款 → 加密回调 → 查单 SUCCESS；重复下单回原结果', async () => {
  received.length = 0;
  const a = await call('POST', '/v3/pay/transactions/native', order('NATIVE0001'));
  const again = await call('POST', '/v3/pay/transactions/native', order('NATIVE0001'));
  assert.deepEqual(again.json, a.json);
  const q0 = await call('GET', `/v3/pay/transactions/out-trade-no/NATIVE0001?mchid=${MCHID}`);
  assert.equal(q0.json.trade_state, 'NOTPAY');
  const paid = await ctl('POST', '/_mock/transactions/NATIVE0001/pay');
  assert.equal(paid.status, 200);
  assert.equal(paid.json.notification.delivered, true);
  assert.equal(received.length, 1);
  assert.ok(received[0].ok);
  assert.equal(received[0].event, 'TRANSACTION.SUCCESS');
  assert.equal(received[0].plain.trade_state, 'SUCCESS');
  assert.equal(received[0].plain.amount.payer_total, 10);
  const q = await call('GET', `/v3/pay/transactions/out-trade-no/NATIVE0001?mchid=${MCHID}`);
  assert.equal(q.json.trade_state, 'SUCCESS');
  assert.ok(q.json.transaction_id);
  assert.equal((await call('POST', '/v3/pay/transactions/out-trade-no/NATIVE0001/close', { mchid: MCHID })).json.code, 'ORDERPAID');
});

test('H5 下单要付款人 IP 与场景类型，返回可打开的付款页，付款后查单为 MWEB', async () => {
  const miss = await call('POST', '/v3/pay/transactions/h5', order('H5PAY00001'));
  assert.equal(miss.status, 400);
  const scene = { scene_info: { payer_client_ip: '203.0.113.9', h5_info: { type: 'Wap' } } };
  const ok = await call('POST', '/v3/pay/transactions/h5', order('H5PAY00001', scene));
  assert.equal(ok.status, 200);
  const back = 'https://www.example.test/checkout/result?parent=P1';
  const page = await fetch(`${ok.json.h5_url}&redirect_url=${encodeURIComponent(back)}`);
  assert.equal(page.status, 200);
  assert.ok((await page.text()).includes(back));
  const evil = await fetch(`${ok.json.h5_url}&redirect_url=${encodeURIComponent('javascript:alert(1)//</script>')}`);
  assert.ok(!(await evil.text()).includes('alert(1)'));
  await ctl('POST', '/_mock/transactions/H5PAY00001/pay');
  const q = await call('GET', `/v3/pay/transactions/out-trade-no/H5PAY00001?mchid=${MCHID}`);
  assert.equal(q.json.trade_state, 'SUCCESS');
  assert.equal(q.json.trade_type, 'MWEB');
});

test('JSAPI 要 openid；关单 204；不存在 404 ORDER_NOT_EXIST', async () => {
  const miss = await call('POST', '/v3/pay/transactions/jsapi', order('JSAPI00001'));
  assert.equal(miss.status, 400);
  const ok = await call('POST', '/v3/pay/transactions/jsapi', order('JSAPI00001', { payer: { openid: 'oUser1' } }));
  assert.match(ok.json.prepay_id, /^wx/);
  const closed = await call('POST', '/v3/pay/transactions/out-trade-no/JSAPI00001/close', { mchid: MCHID });
  assert.equal(closed.status, 204);
  assert.ok(verifyPlatform(closed.headers, ''));
  const q = await call('GET', `/v3/pay/transactions/out-trade-no/NOPE000001?mchid=${MCHID}`);
  assert.equal(q.status, 404);
  assert.equal(q.json.code, 'ORDER_NOT_EXIST');
});

test('退款先 PROCESSING，稍后 SUCCESS 并回调；超额退款拒绝；退款单号幂等', async () => {
  await call('POST', '/v3/pay/transactions/native', order('REFUND0001'));
  await ctl('POST', '/_mock/transactions/REFUND0001/pay');
  received.length = 0;
  const body = { out_trade_no: 'REFUND0001', out_refund_no: 'R-0001', reason: '测试', notify_url: notifyUrl(), amount: { refund: 6, total: 10, currency: 'CNY' } };
  const r = await call('POST', '/v3/refund/domestic/refunds', body);
  assert.equal(r.status, 200);
  assert.equal(r.json.status, 'PROCESSING');
  assert.equal(r.json.amount.refund, 6);
  assert.equal((await call('POST', '/v3/refund/domestic/refunds', body)).json.refund_id, r.json.refund_id);
  const over = await call('POST', '/v3/refund/domestic/refunds', { ...body, out_refund_no: 'R-0002', amount: { refund: 5, total: 10, currency: 'CNY' } });
  assert.equal(over.status, 400);
  await waitFor(() => received.length === 1);
  assert.equal(received[0].event, 'REFUND.SUCCESS');
  assert.equal(received[0].plain.refund_status, 'SUCCESS');
  assert.equal((await call('GET', '/v3/refund/domestic/refunds/R-0001')).json.status, 'SUCCESS');
});

test('控制接口给退款定 ABNORMAL', async () => {
  await call('POST', '/v3/pay/transactions/native', order('REFUND0002'));
  await ctl('POST', '/_mock/transactions/REFUND0002/pay');
  await call('POST', '/v3/refund/domestic/refunds', { out_trade_no: 'REFUND0002', out_refund_no: 'R-0003', notify_url: notifyUrl(), amount: { refund: 10, total: 10, currency: 'CNY' } });
  received.length = 0;
  const res = await ctl('POST', '/_mock/refunds/R-0003/result?status=ABNORMAL');
  assert.equal(res.json.refund.status, 'ABNORMAL');
  assert.equal(received[0].event, 'REFUND.ABNORMAL');
});

test('交易账单：元数据 + 下载，SHA1 一致，列与汇总行符合接入包解析', async () => {
  const today = new Date(Date.now() + 8 * 3600 * 1000).toISOString().slice(0, 10);
  const meta = await call('GET', `/v3/bill/tradebill?bill_date=${today}&bill_type=ALL`);
  assert.equal(meta.status, 200);
  const url = new URL(meta.json.download_url);
  const file = await call('GET', url.pathname + url.search);
  assert.equal(createHash('sha1').update(Buffer.from(file.text, 'utf8')).digest('hex'), meta.json.hash_value);
  const lines = file.text.split('\r\n');
  for (const col of ['交易时间', '微信订单号', '商户订单号', '交易状态', '货币种类', '应结订单金额', '商户退款单号', '退款金额', '手续费']) {
    assert.ok(lines[0].split(',').includes(col), col);
  }
  assert.ok(lines.some((l) => l.startsWith('`') && l.includes('`REFUND0001') && l.includes('`SUCCESS')));
  assert.ok(lines.some((l) => l.includes('`R-0001') && l.includes('`REFUND')));
  assert.ok(lines.some((l) => l.startsWith('总交易单数')));
  const none = await call('GET', '/v3/bill/tradebill?bill_date=2020-01-01&bill_type=ALL');
  assert.equal(none.json.code, 'NO_STATEMENT_EXIST');
});

test('小程序 stable_token 与发货信息录入；token 不对回 40001', async () => {
  const mp = async (path, body) => (await fetch(base + path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })).json();
  assert.equal((await mp('/cgi-bin/stable_token', { grant_type: 'client_credential', appid: APPID, secret: 'wrong' })).errcode, 40125);
  const t = await mp('/cgi-bin/stable_token', { grant_type: 'client_credential', appid: APPID, secret: 'mock-secret' });
  assert.ok(t.access_token);
  assert.equal((await mp('/wxa/sec/order/upload_shipping_info?access_token=bad', {})).errcode, 40001);
  const up = await mp(`/wxa/sec/order/upload_shipping_info?access_token=${t.access_token}`, {
    order_key: { order_number_type: 2, transaction_id: '42000001' }, logistics_type: 1, delivery_mode: 1,
    shipping_list: [{ tracking_no: 'SF1234567890', express_company: 'SF', item_desc: '商品', contact: { receiver_contact: '138****0000' } }],
  });
  assert.equal(up.errcode, 0);
  const list = await ctl('GET', '/_mock/shipping');
  assert.equal(list.json.uploads[0].shipping_list[0].tracking_no, 'SF1234567890');
  assert.equal(list.json.uploads[0].shipping_list[0].contact, undefined);
  const key = (no) => ({ order_number_type: 1, mchid: '1900000001', out_trade_no: no });
  const combined = `/wxa/sec/order/upload_combined_shipping_info?access_token=${t.access_token}`;
  assert.notEqual((await mp(combined, { order_key: key('C1') })).errcode, 0);
  assert.equal((await mp(combined, { order_key: key('C1'), sub_orders: [{ order_key: key('C1_01'), logistics_type: 1, delivery_mode: 1, shipping_list: [{ tracking_no: 'YT1', express_company: 'YTO' }] }] })).errcode, 0);
  assert.equal((await ctl('GET', '/_mock/shipping')).json.uploads[0].sub_orders[0].shipping_list[0].tracking_no, 'YT1');
});

test('小程序登录换 openid 与手机号快速验证', async () => {
  const get = async (q) => {
    const r = await fetch(`${base}/sns/jscode2session?${q}`);
    assert.match(r.headers.get('content-type'), /text\/plain/);
    return JSON.parse(await r.text());
  };
  const ok = (code) => get(`appid=${APPID}&secret=mock-secret&js_code=${code}&grant_type=authorization_code`);
  assert.equal((await get(`appid=${APPID}&secret=wrong&js_code=x&grant_type=authorization_code`)).errcode, 40125);
  assert.equal((await get(`appid=wxother&secret=mock-secret&js_code=x&grant_type=authorization_code`)).errcode, 40013);
  const a = await ok('mock-alice');
  assert.match(a.openid, /^oMOCK/);
  assert.equal((await ok('mock-alice')).openid, a.openid);
  assert.notEqual((await ok('mock-bob')).openid, a.openid);
  assert.equal((await ok('0a1B2c')).openid, (await ok('9z8Y7x')).openid);
  const post = async (path, body) => (await fetch(base + path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })).json();
  const t = await post('/cgi-bin/stable_token', { grant_type: 'client_credential', appid: APPID, secret: 'mock-secret' });
  assert.equal((await post('/wxa/business/getuserphonenumber?access_token=bad', { code: 'x' })).errcode, 40001);
  const p1 = await post(`/wxa/business/getuserphonenumber?access_token=${t.access_token}`, { code: '13800138000' });
  assert.equal(p1.phone_info.purePhoneNumber, '13800138000');
  assert.equal(p1.phone_info.countryCode, '86');
  const p2 = await post(`/wxa/business/getuserphonenumber?access_token=${t.access_token}`, { code: 'devtools-code' });
  assert.match(p2.phone_info.purePhoneNumber, /^139\d{8}$/);
});

test('故障注入：下单 SYSTEM_ERROR 一次后恢复；reset 清空', async () => {
  await ctl('POST', '/_mock/fault', { op: 'create', status: 500, code: 'SYSTEM_ERROR', count: 1 });
  assert.equal((await call('POST', '/v3/pay/transactions/native', order('FAULT00001'))).status, 500);
  assert.equal((await call('POST', '/v3/pay/transactions/native', order('FAULT00001'))).status, 200);
  await ctl('POST', '/_mock/reset');
  assert.equal((await ctl('GET', '/_mock/orders')).json.orders.length, 0);
});

const COMBINE = {
  combine_appid: APPID, combine_mchid: MCHID, combine_out_trade_no: 'TXNCOMBINE1', combine_payer_info: { openid: 'o-1' },
  sub_orders: [['1900000109', '01', 8000, 500], ['1900000110', '02', 2050, 0]].map(([sub, n, fen, subsidy]) => ({
    mchid: MCHID, sub_mchid: sub, out_trade_no: `TXNCOMBINE1_${n}`, attach: n, description: '订单', amount: { total_amount: fen, currency: 'CNY' },
    settle_info: { profit_sharing: true, ...(subsidy ? { subsidy_amount: subsidy } : {}) },
  })),
};

test('平台收付通：合单付款、补差、分账、完结、回退、退款', async () => {
  received.length = 0;
  const notifyUrl = `http://127.0.0.1:${receiver.address().port}/cb`;
  assert.match((await call('POST', '/v3/combine-transactions/jsapi', { ...COMBINE, notify_url: notifyUrl })).json.prepay_id, /^wx/);
  assert.equal((await ctl('POST', '/_mock/transactions/TXNCOMBINE1/pay')).json.notification.delivered, true);
  const paid = received.at(-1).plain;
  assert.equal(paid.combine_out_trade_no, 'TXNCOMBINE1');
  assert.deepEqual(paid.sub_orders.map((s) => s.trade_state), ['SUCCESS', 'SUCCESS']);
  assert.equal((await call('POST', '/v3/combine-transactions/out-trade-no/TXNCOMBINE1/close', {})).json.code, 'ORDERPAID');

  const txn = paid.sub_orders[0].transaction_id;
  const E = '/v3/ecommerce/profitsharing/';
  const ref = { sub_mchid: '1900000109', transaction_id: txn };
  const frozen = async () => (await call('GET', `${E}orders/${txn}/amounts`)).json.unsplit_amount;
  assert.equal(await frozen(), 7952); // 8000 减 0.6% 手续费
  const shareOf = (fen) => call('POST', `${E}orders`, { ...ref, out_order_no: 'PS1', finish: false, receivers: [{ type: 'MERCHANT_ID', receiver_account: MCHID, amount: fen, description: '服务费' }] });
  assert.match((await shareOf(800)).json.message, /补贴/);
  const subsidize = (fen) => call('POST', '/v3/ecommerce/subsidies/create', { ...ref, amount: fen, description: 'x', out_subsidy_no: 'PB1' });
  assert.equal((await subsidize(501)).status, 400);
  assert.equal((await subsidize(500)).json.result, 'SUCCESS');
  assert.equal(await frozen(), 8452);
  assert.equal((await shareOf(3000)).json.code, 'RULE_LIMIT');
  assert.equal((await shareOf(800)).json.status, 'PROCESSING');
  assert.equal((await shareOf(800)).json.status, 'PROCESSING');
  const q = await call('GET', `${E}orders?sub_mchid=1900000109&transaction_id=${txn}&out_order_no=PS1`);
  assert.equal(q.json.receivers[0].result, 'SUCCESS');
  assert.equal((await call('POST', `${E}finish-order`, { ...ref, out_order_no: 'PS1-F', description: '完结' })).status, 200);
  assert.equal((await ctl('GET', '/_mock/ecommerce')).json.balances['1900000109'], 7652);
  const back = { sub_mchid: '1900000109', out_order_no: 'PS1', out_return_no: 'PR1', return_mchid: MCHID, amount: 100, description: '退' };
  assert.equal((await call('POST', `${E}returnorders`, back)).json.result, 'SUCCESS');
  assert.equal((await call('POST', `${E}returnorders`, { ...back, out_return_no: 'PR2', amount: 701 })).json.code, 'NOT_ENOUGH');

  const refund = (no, sub, n, fen, total) => call('POST', '/v3/ecommerce/refunds/apply', { sub_mchid: sub, sp_appid: APPID, out_trade_no: `TXNCOMBINE1_${n}`, out_refund_no: no, notify_url: notifyUrl, amount: { refund: fen, total, currency: 'CNY' } });
  assert.equal((await refund('RA1', '1900000109', '01', 1000, 8000)).json.status, undefined);
  await waitFor(() => received.some((r) => r.event === 'REFUND.SUCCESS'));
  assert.equal((await call('GET', '/v3/ecommerce/refunds/out-refund-no/RA1?sub_mchid=1900000109')).json.status, 'SUCCESS');
  await ctl('POST', '/_mock/sellers/1900000109/balance?fen=0');
  assert.equal((await refund('RA2', '1900000109', '01', 1000, 8000)).json.code, 'NOT_ENOUGH');
  assert.equal((await refund('RA3', '1900000110', '02', 2050, 2050)).status, 200); // 未分账从冻结的钱退
});

test('平台收付通：进件状态与图片上传', async () => {
  const meta = '{"filename":"image.png","sha256":"x"}';
  const ts = String(Math.floor(Date.now() / 1000));
  const sig = rsaSign(merchant.privateKey, `POST\n/v3/merchant/media/upload\n${ts}\nn\n${meta}\n`);
  const up = await fetch(`${base}/v3/merchant/media/upload`, {
    method: 'POST',
    headers: { Authorization: `${AUTH_SCHEMA} mchid="${MCHID}",nonce_str="n",signature="${sig}",timestamp="${ts}",serial_no="S"`, 'Content-Type': 'multipart/form-data; boundary=b' },
    body: `--b\r\nContent-Disposition: form-data; name="meta";\r\nContent-Type: application/json\r\n\r\n${meta}\r\n--b\r\nContent-Disposition: form-data; name="file"; filename="image.png";\r\nContent-Type: image/png\r\n\r\nPNG\r\n--b--\r\n`,
  });
  assert.match((await up.json()).media_id, /^MOCK_MEDIA_/);

  const body = { out_request_no: 'AP1', organization_type: '2', merchant_shortname: '店', business_license_info: {}, id_card_info: {}, account_info: { bank_account_type: '74' }, contact_info: {}, sales_scene_info: {} };
  const state = async () => (await call('GET', '/v3/ecommerce/applyments/out-request-no/AP1')).json;
  assert.equal((await call('POST', '/v3/ecommerce/applyments/', { ...body, account_info: { bank_account_type: '75' } })).status, 400);
  assert.equal((await call('POST', '/v3/ecommerce/applyments/', body)).json.out_request_no, 'AP1');
  assert.equal((await call('POST', '/v3/ecommerce/applyments/', body)).json.code, 'RESOURCE_ALREADY_EXISTS');
  await ctl('POST', '/_mock/applyments/AP1/state?state=REJECTED&reason=blur');
  assert.equal((await state()).audit_detail[0].reject_reason, 'blur');
  assert.equal((await call('POST', '/v3/ecommerce/applyments/', body)).status, 200);
  await ctl('POST', '/_mock/applyments/AP1/state?state=NEED_SIGN');
  assert.match((await state()).sign_url, /_mock\/sign/);
  await ctl('POST', '/_mock/applyments/AP1/state?state=FINISH');
  assert.match((await state()).sub_mchid, /^19\d{8}$/);
});
