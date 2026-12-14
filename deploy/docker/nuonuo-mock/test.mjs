import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { createMockServer, sign, ISSUE, QUERY } from './server.mjs';

const APP_KEY = 'mockAppKey01';
const APP_SECRET = 'mockAppSecret0123456789';
const TAX_NO = '339902999999789113';
let server;
let base;
let token;

before(async () => {
  server = createMockServer({ log: () => {}, appKey: APP_KEY, appSecret: APP_SECRET, sellerTaxNo: TAX_NO, issueDelayMs: 400 });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  base = `http://127.0.0.1:${server.address().port}`;
});

after(async () => new Promise((r) => server.close(r)));

async function fetchToken(secret = APP_SECRET) {
  const res = await fetch(`${base}/accessToken`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=utf-8' },
    body: `client_id=${APP_KEY}&client_secret=${encodeURIComponent(secret)}&grant_type=client_credentials`,
  });
  return { status: res.status, json: await res.json() };
}

/** 与接入包 call() 一样拼地址、签名与请求头。 */
async function call(method, body, { secret = APP_SECRET, accessToken = token, userTax = TAX_NO } = {}) {
  const json = JSON.stringify(body);
  const senid = randomUUID().replace(/-/g, '');
  const nonce = String(10_000_000 + Math.floor(Math.random() * 89_999_999));
  const ts = Math.floor(Date.now() / 1000);
  const res = await fetch(`${base}/open/v1/services?senid=${senid}&nonce=${nonce}&timestamp=${ts}&appkey=${APP_KEY}`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json;charset=utf-8',
      'X-Nuonuo-Sign': sign(secret, APP_KEY, senid, nonce, ts, json),
      accessToken,
      userTax,
      method,
    },
    body: json,
  });
  return res.json();
}

const order = (orderNo, extra = {}) => ({
  order: {
    buyerName: '张三', buyerPhone: '13800138000', salerTaxNum: TAX_NO, clerk: '开票员', orderNo, invoiceDate: '2026-12-05 10:00:00',
    invoiceType: '1', invoiceLine: 'pc', pushMode: '1', naturalPersonFlag: '1',
    invoiceDetail: [{ goodsName: '电水壶', goodsCode: '1090511010000000000', withTaxFlag: '1', price: '59', num: '1', taxRate: '0.13',
      tax: '6.79', taxExcludedAmount: '52.21', taxIncludedAmount: '59.00', invoiceLineProperty: '0' }],
    ...extra,
  },
});

const waitFor = async (pred, ms = 3000) => {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    if (await pred()) return;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error('timeout');
};

test('换 accessToken：密钥不对 401；对了回 24 小时令牌并计次', async () => {
  assert.equal((await fetchToken('wrong')).status, 401);
  const ok = await fetchToken();
  assert.equal(ok.status, 200);
  assert.equal(ok.json.expires_in, 86400);
  token = ok.json.access_token;
  assert.equal((await (await fetch(`${base}/_mock/tokens`)).json()).issued, 1);
});

test('签名不对 070301、令牌不对 070314（接入包按 0703 前缀归鉴权失败）', async () => {
  assert.equal((await call(QUERY, { orderNos: ['X'] }, { secret: 'bad' })).code, '070301');
  assert.equal((await call(QUERY, { orderNos: ['X'] }, { accessToken: 'bad' })).code, '070314');
});

test('开票受理 E0000 → 开票中 20 → 开具成功 2（数电号码、PDF）；订单号重复 E9106', async () => {
  const r = await call(ISSUE, order('INV-0001'));
  assert.equal(r.code, 'E0000');
  const serial = r.result.invoiceSerialNum;
  assert.ok(serial);
  const q0 = await call(QUERY, { serialNos: [], orderNos: ['INV-0001'], isOfferInvoiceDetail: '0' });
  assert.equal(q0.result[0].status, '20');
  assert.equal((await call(ISSUE, order('INV-0001'))).code, 'E9106');
  let item;
  await waitFor(async () => {
    item = (await call(QUERY, { serialNos: [], orderNos: ['INV-0001'] })).result[0];
    return item.status === '2';
  });
  assert.equal(item.serialNo, serial);
  assert.equal(item.allElectronicInvoiceNumber.length, 20);
  assert.equal(item.orderAmount, '59.00');
  assert.equal(item.taxAmount, '6.79');
  assert.match(item.invoiceTime, /^\d{13}$/);
  const pdf = await fetch(item.pdfUrl);
  assert.equal(pdf.headers.get('content-type'), 'application/pdf');
});

test('校验：销方税号不符、金额不平、专票缺购方税号、商品编码不是 19 位', async () => {
  assert.equal((await call(ISSUE, order('INV-0002'), { userTax: '91330000000000000X' })).code, 'E9102');
  const bad = order('INV-0003');
  bad.order.invoiceDetail[0].tax = '6.80';
  assert.match((await call(ISSUE, bad)).describe, /金额不平/);
  assert.equal((await call(ISSUE, order('INV-0004', { invoiceLine: 'bs' }))).code, 'E9103');
  const code = order('INV-0005');
  code.order.invoiceDetail[0].goodsCode = '109';
  assert.equal((await call(ISSUE, code)).code, 'E9104');
});

test('查无订单返回空数组；控制接口定开具失败 22 带原因', async () => {
  assert.deepEqual((await call(QUERY, { serialNos: [], orderNos: ['NOPE'] })).result, []);
  await call(ISSUE, order('INV-0006'));
  const res = await fetch(`${base}/_mock/invoices/INV-0006/result?status=22&reason=${encodeURIComponent('购方名称不合规')}`, { method: 'POST' });
  assert.equal((await res.json()).status, '22');
  const item = (await call(QUERY, { serialNos: [], orderNos: ['INV-0006'] })).result[0];
  assert.equal(item.status, '22');
  assert.equal(item.failCause, '购方名称不合规');
});

test('故障注入一次后恢复', async () => {
  await fetch(`${base}/_mock/fault`, { method: 'POST', body: JSON.stringify({ method: QUERY, code: '070201', describe: '限流', count: 1 }) });
  assert.equal((await call(QUERY, { orderNos: ['INV-0001'] })).code, '070201');
  assert.equal((await call(QUERY, { orderNos: ['INV-0001'] })).code, 'E0000');
});
