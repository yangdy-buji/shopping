import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import zlib from 'node:zlib';
import { generateKeyPairSync } from 'node:crypto';
import { createMockServer, signContent, rsa2Sign, rsa2Verify, parseForm, beijing, encodeGbk } from './server.mjs';

// 密钥运行时生成（不入库 PEM）；以单行 Base64 DER 传给模拟服务，与部署脚本一致
const der = (k, type) => k.export({ type, format: 'der' }).toString('base64');
const app = generateKeyPairSync('rsa', { modulusLength: 2048 });
const alipay = generateKeyPairSync('rsa', { modulusLength: 2048 });
const APP_ID = '2021000000000001';
let server;
let base;
let receiver;
const received = [];

before(async () => {
  // 异步通知接收端：按接入包的方式验签（排除 sign、sign_type）并回 success
  receiver = http.createServer(async (req, res) => {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const p = parseForm(Buffer.concat(chunks).toString('utf8'));
    received.push({ ok: rsa2Verify(alipay.publicKey, signContent(p, ['sign', 'sign_type']), p.sign), p });
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    res.end('success');
  });
  await new Promise((r) => receiver.listen(0, '127.0.0.1', r));
  server = createMockServer({ log: () => {}, appId: APP_ID, appPublicKey: der(app.publicKey, 'spki'), privateKey: der(alipay.privateKey, 'pkcs8') });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  base = `http://127.0.0.1:${server.address().port}`;
});

after(async () => {
  await new Promise((r) => server.close(r));
  await new Promise((r) => receiver.close(r));
});

const notifyUrl = () => `http://127.0.0.1:${receiver.address().port}/webhooks/payment/alipay/alipay-main`;

/** 与接入包 signed() 一样拼公共参数并签名。 */
function signed(method, biz, extra = {}, key = app.privateKey) {
  const p = { app_id: APP_ID, method, format: 'JSON', charset: 'utf-8', sign_type: 'RSA2', timestamp: beijing(Date.now()), version: '1.0', ...extra, biz_content: JSON.stringify(biz) };
  p.sign = rsa2Sign(key, signContent(p, ['sign']));
  return p;
}

/** 调网关并按接入包的方式验应答签名（应答节点 JSON 原文）。 */
async function call(method, biz, opts = {}) {
  const res = await fetch(`${base}/gateway.do?charset=utf-8`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=utf-8' },
    body: new URLSearchParams(signed(method, biz, {}, opts.key)).toString(),
  });
  const text = await res.text();
  const node = `${method.replace(/\./g, '_')}_response`;
  const raw = text.slice(text.indexOf(':') + 1, text.lastIndexOf(',"sign":'));
  const sign = JSON.parse(text).sign;
  return { status: res.status, body: JSON.parse(text)[node], signed: rsa2Verify(alipay.publicKey, raw, sign) };
}

async function openPage(outTradeNo, total = '64.95', method = 'alipay.trade.page.pay', extra = {}) {
  const expire = beijing(Date.now() + 30 * 60000);
  const p = signed(method, { out_trade_no: outTradeNo, total_amount: total, subject: 'vsshop 订单 P1', product_code: method.endsWith('wap.pay') ? 'QUICK_WAP_WAY' : 'FAST_INSTANT_TRADE_PAY', time_expire: expire },
    { notify_url: notifyUrl(), return_url: 'http://shop.test/checkout/result?parent=P1', ...extra });
  const res = await fetch(`${base}/gateway.do?${new URLSearchParams(p)}`);
  return { status: res.status, html: await res.text() };
}

const ctl = async (method, path, body) => {
  const res = await fetch(base + path, { method, redirect: 'manual', headers: { 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
  const text = await res.text();
  return { status: res.status, location: res.headers.get('location'), json: text.startsWith('{') ? JSON.parse(text) : text };
};

const waitFor = async (pred, ms = 3000) => {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    if (pred()) return;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error('timeout');
};

test('签名不对回 40002 isv.invalid-signature；应答一律带支付宝签名', async () => {
  const other = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const bad = await call('alipay.trade.query', { out_trade_no: 'X1' }, { key: other.privateKey });
  assert.equal(bad.body.code, '40002');
  assert.equal(bad.body.sub_code, 'isv.invalid-signature');
  assert.ok(bad.signed);
  const page = await openPage('BADPAGE1', '1.00', 'alipay.trade.page.pay', { app_id: 'wrong' });
  assert.equal(page.status, 400);
});

test('买家打开支付页前查单 ACQ.TRADE_NOT_EXIST；打开后 WAIT_BUYER_PAY；付款发通知并 302 回 return_url', async () => {
  const before = await call('alipay.trade.query', { out_trade_no: 'TXN00001' });
  assert.equal(before.body.sub_code, 'ACQ.TRADE_NOT_EXIST');
  const page = await openPage('TXN00001');
  assert.equal(page.status, 200);
  assert.match(page.html, /¥64\.95/);
  const q = await call('alipay.trade.query', { out_trade_no: 'TXN00001' });
  assert.equal(q.body.trade_status, 'WAIT_BUYER_PAY');
  assert.ok(q.signed);
  received.length = 0;
  const paid = await ctl('POST', '/_mock/trades/TXN00001/pay?redirect=1');
  assert.equal(paid.status, 302);
  assert.match(paid.location, /^http:\/\/shop\.test\/checkout\/result\?parent=P1&/);
  assert.equal(received.length, 1);
  assert.ok(received[0].ok);
  assert.equal(received[0].p.trade_status, 'TRADE_SUCCESS');
  assert.equal(received[0].p.app_id, APP_ID);
  assert.equal(received[0].p.total_amount, '64.95');
  const after = await call('alipay.trade.query', { out_trade_no: 'TXN00001' });
  assert.equal(after.body.trade_status, 'TRADE_SUCCESS');
  assert.ok(after.body.trade_no);
  assert.equal((await call('alipay.trade.close', { out_trade_no: 'TXN00001' })).body.sub_code, 'ACQ.TRADE_STATUS_ERROR');
});

test('同一商户订单号金额不同拒绝；关单后不能付；手机网站支付要 QUICK_WAP_WAY', async () => {
  await openPage('TXN00002', '10.00');
  assert.equal((await openPage('TXN00002', '11.00')).status, 400);
  assert.equal((await call('alipay.trade.close', { out_trade_no: 'TXN00002' })).body.code, '10000');
  assert.equal((await ctl('POST', '/_mock/trades/TXN00002/pay')).status, 409);
  assert.equal((await openPage('WAP00001', '5.00', 'alipay.trade.wap.pay')).status, 200);
});

test('部分退款 fund_change=Y；重复请求号 N；超额拒绝；退完交易关闭；退款查询 REFUND_SUCCESS；退款后有状态同步通知', async () => {
  await openPage('TXN00003', '20.00');
  await ctl('POST', '/_mock/trades/TXN00003/pay');
  received.length = 0;
  const r1 = await call('alipay.trade.refund', { out_trade_no: 'TXN00003', refund_amount: '5.00', out_request_no: 'RA1' });
  assert.equal(r1.body.fund_change, 'Y');
  assert.equal(r1.body.refund_fee, '5.00');
  assert.equal((await call('alipay.trade.refund', { out_trade_no: 'TXN00003', refund_amount: '5.00', out_request_no: 'RA1' })).body.fund_change, 'N');
  assert.equal((await call('alipay.trade.refund', { out_trade_no: 'TXN00003', refund_amount: '15.01', out_request_no: 'RA2' })).body.sub_code, 'ACQ.REFUND_AMT_NOT_EQUAL_TOTAL');
  assert.equal((await call('alipay.trade.refund', { out_trade_no: 'TXN00003', refund_amount: '15.00', out_request_no: 'RA2' })).body.fund_change, 'Y');
  assert.equal((await call('alipay.trade.query', { out_trade_no: 'TXN00003' })).body.trade_status, 'TRADE_CLOSED');
  const rq = await call('alipay.trade.fastpay.refund.query', { out_trade_no: 'TXN00003', out_request_no: 'RA2' });
  assert.equal(rq.body.refund_status, 'REFUND_SUCCESS');
  assert.equal(rq.body.refund_amount, '15.00');
  const none = await call('alipay.trade.fastpay.refund.query', { out_trade_no: 'TXN00003', out_request_no: 'NOPE' });
  assert.equal(none.body.code, '10000');
  assert.equal(none.body.refund_amount, undefined);
  await waitFor(() => received.length === 2);
  assert.ok(received.every((r) => r.ok));
  assert.deepEqual(received.map((r) => r.p.out_biz_no).sort(), ['RA1', 'RA2']);
});

test('交易账单：下载 zip，GBK 的业务明细 CSV 带接入包要的列，交易与退款各有一行', async () => {
  const today = beijing(Date.now()).slice(0, 10);
  const meta = await call('alipay.data.dataservice.bill.downloadurl.query', { bill_type: 'trade', bill_date: today });
  assert.equal(meta.body.code, '10000');
  const url = new URL(meta.body.bill_download_url);
  const buf = Buffer.from(await (await fetch(`${base}${url.pathname}`)).arrayBuffer());
  // 读 zip：逐个本地文件头
  const files = {};
  for (let i = 0; buf.readUInt32LE(i) === 0x04034b50;) {
    const size = buf.readUInt32LE(i + 18);
    const nameLen = buf.readUInt16LE(i + 26);
    const name = new TextDecoder('gbk').decode(buf.subarray(i + 30, i + 30 + nameLen));
    files[name] = new TextDecoder('gbk').decode(zlib.inflateRawSync(buf.subarray(i + 30 + nameLen, i + 30 + nameLen + size)));
    i += 30 + nameLen + size;
  }
  const detail = Object.entries(files).find(([n]) => n.includes('业务明细') && !n.includes('汇总'));
  assert.ok(detail, Object.keys(files).join());
  assert.ok(Object.keys(files).some((n) => n.includes('业务明细(汇总)')));
  const lines = detail[1].split('\r\n');
  const header = lines.find((l) => l.includes('支付宝交易号')).split(',').map((h) => h.replace('（元）', ''));
  for (const col of ['支付宝交易号', '商户订单号', '业务类型', '完成时间', '商家实收', '服务费', '退款批次号/请求号']) assert.ok(header.includes(col), col);
  const rows = lines.filter((l) => l.includes('TXN00003')).map((l) => l.split(',').map((f) => f.trim()));
  const at = (r, c) => r[header.indexOf(c)];
  assert.ok(rows.some((r) => at(r, '业务类型') === '交易' && at(r, '商家实收') === '20.00' && at(r, '服务费') === '-0.12'));
  assert.ok(rows.some((r) => at(r, '业务类型') === '退款' && at(r, '商家实收') === '-15.00' && at(r, '退款批次号/请求号') === 'RA2'));
  assert.equal((await call('alipay.data.dataservice.bill.downloadurl.query', { bill_type: 'trade', bill_date: '2020-01-01' })).body.sub_code, 'isp.bill_not_exist');
});

test('GBK 编码：ASCII 原样，汉字两字节', () => {
  assert.deepEqual([...encodeGbk('A支付')], [0x41, 0xd6, 0xa7, 0xb8, 0xb6]);
});

test('故障注入一次后恢复；reset 清空', async () => {
  await ctl('POST', '/_mock/fault', { method: 'alipay.trade.query', code: '20000', subCode: 'isp.unknow-error', count: 1 });
  assert.equal((await call('alipay.trade.query', { out_trade_no: 'TXN00001' })).body.code, '20000');
  assert.equal((await call('alipay.trade.query', { out_trade_no: 'TXN00001' })).body.code, '10000');
  await ctl('POST', '/_mock/reset');
  assert.equal((await ctl('GET', '/_mock/trades')).json.trades.length, 0);
});
