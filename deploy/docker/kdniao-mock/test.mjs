import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { createMockServer, dataSign } from './server.mjs';

const API_KEY = 'mock-api-key';
const EBID = '1999999';
let server;
let clock = 0; // 加在当前时间上的毫秒数，测有效期用
let base;
let receiver;
const received = [];

function parseForm(text) {
  return Object.fromEntries(
    text.split('&').filter(Boolean).map((p) => {
      const i = p.indexOf('=');
      return [decodeURIComponent(p.slice(0, i)), decodeURIComponent(p.slice(i + 1).replace(/\+/g, ' '))];
    }),
  );
}

before(async () => {
  // 推送接收端：按接入包的方式验签并回 JSON 应答
  receiver = http.createServer(async (req, res) => {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const form = parseForm(Buffer.concat(chunks).toString('utf8'));
    received.push(form);
    const ok = form.DataSign === dataSign(form.RequestData, API_KEY);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ EBusinessID: EBID, UpdateTime: '2026-12-05 10:00:00', Success: ok, Reason: '' }));
  });
  await new Promise((r) => receiver.listen(0, '127.0.0.1', r));
  server = createMockServer({
    log: () => {},
    now: () => Date.now() + clock,
    apiKey: API_KEY,
    eBusinessId: EBID,
    pushUrl: `http://127.0.0.1:${receiver.address().port}/webhooks/logistics/kdniao/kdniao-sf`,
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  base = `http://127.0.0.1:${server.address().port}`;
});

after(() => {
  server.close();
  receiver.close();
});

async function call(type, data, { key = API_KEY, ebid = EBID } = {}) {
  const requestData = JSON.stringify(data);
  const body = new URLSearchParams({
    RequestData: requestData,
    EBusinessID: ebid,
    RequestType: type,
    DataSign: dataSign(requestData, key),
    DataType: '2',
  });
  const res = await fetch(`${base}/api/EOrderService`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=utf-8' },
    body,
  });
  assert.equal(res.status, 200);
  return res.json();
}

const party = (name, province) => ({ Name: name, Mobile: '13800001234', ProvinceName: province, CityName: '某市', ExpAreaName: '某区', Address: '某路 1 号' });
const order = (code, extra = {}) => ({
  OrderCode: code,
  ShipperCode: 'SF',
  PayType: 3,
  ExpType: '1',
  LogisticsRouteCode: 'OPEN',
  Sender: party('仓库', '浙江省'),
  Receiver: party('买家', '广东省'),
  Commodity: [{ GoodsName: '商品' }],
  Quantity: 1,
  ...extra,
});

test('DataSign 与独立计算的向量一致（Base64(小写十六进制 MD5(原文 + ApiKey))，UTF-8）', () => {
  // printf '%s' '<原文>testApiKey中文' | md5 | base64
  assert.equal(
    dataSign('{"OrderCode":"","ShipperCode":"SF","LogisticCode":"SF1000000000001"}', 'testApiKey中文'),
    'NDQ2N2NkOThhZjA1ZTk2NDVhZGYzMjY5NGQ2MjMwY2E=',
  );
});

test('签名或用户 ID 不符回 104', async () => {
  assert.equal((await call('1007', order('BAD-1'), { key: 'wrong' })).ResultCode, '104');
  assert.equal((await call('1007', order('BAD-2'), { ebid: '1' })).ResultCode, '104');
});

test('1007 下单出顺丰运单号；同一订单编号再下单回 106 与第一次的运单号；缺字段回 101', async () => {
  const r = await call('1007', order('D1-1'));
  assert.equal(r.Success, true);
  assert.equal(r.ResultCode, '100');
  assert.match(r.Order.LogisticCode, /^SF\d{12}$/);
  const again = await call('1007', order('D1-1'));
  assert.equal(again.ResultCode, '106');
  assert.equal(again.Order.LogisticCode, r.Order.LogisticCode);
  const bad = await call('1007', order('D1-2', { Receiver: { Name: '买家' } }));
  assert.equal(bad.ResultCode, '101');
});

test('1157 返回面单地址，下载得到 PDF', async () => {
  const r = await call('1007', order('D2-1'));
  const no = r.Order.LogisticCode;
  const t = await call('1157', { OrderCode: 'D2-1', ShipperCode: 'SF', LogisticCode: no, Data: [{ LogisticCode: no, WaybillType: 1 }] });
  assert.equal(t.Success, true);
  const url = t.Order.TemplateData[0].TemplateUrl;
  assert.equal(t.Order.TemplateData[0].WaybillType, '1');
  const pdf = await fetch(url);
  assert.equal(pdf.status, 200);
  assert.equal(pdf.headers.get('content-type'), 'application/pdf');
  assert.equal(Buffer.from(await pdf.arrayBuffer()).subarray(0, 5).toString('latin1'), '%PDF-');
});

test('订阅（顺丰要手机号后四位）、推送带签名且按订阅类型、查询返回轨迹；揽收后不能取消', async () => {
  const r = await call('1007', order('D3-1'));
  const no = r.Order.LogisticCode;
  assert.equal((await call('8008', { ShipperCode: 'SF', LogisticCode: no })).ResultCode, '101');
  assert.equal((await call('8008', { ShipperCode: 'SF', LogisticCode: no, CustomerName: '1234' })).Success, true);
  const empty = await call('8001', { ShipperCode: 'SF', LogisticCode: no, CustomerName: '1234' });
  assert.equal(empty.Success, false);
  assert.deepEqual(empty.Traces, []);

  const adv = await (await fetch(`${base}/_mock/tracks/${no}/advance?state=1`, { method: 'POST' })).json();
  assert.equal(adv.push.delivered, true);
  assert.equal(adv.push.type, '102');
  const pushed = received.at(-1);
  assert.equal(pushed.RequestType, '102');
  const data = JSON.parse(pushed.RequestData);
  assert.equal(data.EBusinessID, EBID);
  assert.equal(data.Data[0].LogisticCode, no);
  assert.equal(data.Data[0].OrderCode, 'D3-1');
  assert.equal(data.Data[0].Traces[0].Action, '1');
  assert.match(data.Data[0].Traces[0].AcceptTime, /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/);

  await fetch(`${base}/_mock/tracks/${no}/advance?state=202&station=${encodeURIComponent('快递员张师傅派件中')}`, { method: 'POST' });
  const q = await call('8001', { ShipperCode: 'SF', LogisticCode: no, CustomerName: '1234' });
  assert.equal(q.Success, true);
  assert.equal(q.State, '2');
  assert.equal(q.StateEx, '202');
  assert.equal(q.Traces.length, 2);
  assert.equal(q.Traces[1].AcceptStation, '快递员张师傅派件中');

  const cancel = await call('1147', { ShipperCode: 'SF', OrderCode: 'D3-1', ExpNo: no });
  assert.equal(cancel.Success, false);
  assert.equal(cancel.ResultCode, '209');
});

test('没走 PDF 模式或下单超过 24 小时取不到面单文件', async () => {
  const file = (code, no) => call('1157', { OrderCode: code, ShipperCode: 'SF', LogisticCode: no, Data: [{ LogisticCode: no, WaybillType: 1 }] });
  const html = await call('1007', order('P1-1', { LogisticsRouteCode: undefined }));
  assert.equal((await file('P1-1', html.Order.LogisticCode)).Success, false);
  const pdf = await call('1007', order('P1-2'));
  assert.equal((await file('P1-2', pdf.Order.LogisticCode)).Success, true);
  clock = 25 * 3600 * 1000;
  try {
    assert.match((await file('P1-2', pdf.Order.LogisticCode)).Reason, /过期/);
  } finally {
    clock = 0;
  }
});

test('上门取件（IsNotice = 0）必须带取件时段', async () => {
  assert.equal((await call('1007', order('N1-1', { IsNotice: 0 }))).ResultCode, '101');
  const slot = { IsNotice: 0, StartDate: '2026-12-24 09:00:00', EndDate: '2026-12-24 18:00:00' };
  assert.equal((await call('1007', order('N1-2', { ...slot, EndDate: slot.StartDate }))).ResultCode, '101');
  assert.equal((await call('1007', order('N1-3', slot))).Success, true);
});

test('中通订阅与查询也要手机号后四位，其他快递公司不可传', async () => {
  assert.equal((await call('8008', { ShipperCode: 'ZTO', LogisticCode: '73' })).ResultCode, '101');
  assert.equal((await call('8001', { ShipperCode: 'ZTO', LogisticCode: '73' })).ResultCode, '101');
  assert.equal((await call('8008', { ShipperCode: 'ZTO', LogisticCode: '73', CustomerName: '1234' })).Success, true);
  assert.equal((await call('8008', { ShipperCode: 'YTO', LogisticCode: 'YT1', CustomerName: '1234' })).ResultCode, '101');
  assert.equal((await call('8008', { ShipperCode: 'YTO', LogisticCode: 'YT1' })).Success, true);
});

test('未揽收可取消；故障注入让下一次 1007 回指定结果码', async () => {
  const r = await call('1007', order('D4-1'));
  assert.equal((await call('1147', { ShipperCode: 'SF', OrderCode: 'D4-1', ExpNo: r.Order.LogisticCode })).Success, true);
  await fetch(`${base}/_mock/fault`, { method: 'POST', body: JSON.stringify({ code: '201', reason: '地址不全', count: 1 }) });
  const f = await call('1007', order('D4-2'));
  assert.equal(f.ResultCode, '201');
  assert.equal(f.Success, false);
  assert.equal((await call('1007', order('D4-3'))).Success, true);
  const orders = await (await fetch(`${base}/_mock/orders`)).json();
  assert.ok(orders.orders.some((o) => o.orderCode === 'D4-1' && o.cancelled));
});

// ---- 即时配送（cn-#170） ----

async function instant(type, data, { key = API_KEY } = {}) {
  const requestData = JSON.stringify(data);
  const res = await fetch(`${base}/tcpapi/orderdist`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=utf-8' },
    body: new URLSearchParams({ requestData, customerCode: EBID, interfaceType: type, dataSign: dataSign(requestData, key) }),
  });
  assert.equal(res.status, 200);
  return res.json();
}

const point = (latitude) => ({ provinceName: '浙江省', cityName: '杭州市', areaName: '余杭区', address: '某路 1 号', name: '某人', mobile: '13800001234', longitude: 120, latitude });
const draft = (extra = {}) => ({
  goodsType: 99, goodsNum: 1, totalWeight: 1, totalVolume: 5000, lbsType: 2, goodsList: [{ goodsName: '商品' }],
  sender: point(30.3), receiver: point(30.32), ...extra,
});

test('instant: quote, create, push, cancel', async () => {
  await fetch(`${base}/_mock/reset`, { method: 'POST' });
  const quotes = await instant('2201', draft({ intraCode: 'SFTC,SS' }));
  assert.equal(quotes.resultCode, 100);
  assert.deepEqual(quotes.data.map((q) => q.intraCode), ['SFTC', 'SS']);
  assert.equal((await instant('2201', draft({ receiver: point(31.3) }))).resultCode, 2012);
  assert.equal((await instant('2201', draft(), { key: 'wrong' })).reason, '签名错误');

  const notifyUrl = `http://127.0.0.1:${receiver.address().port}/webhooks/instant/kdniao-instant/kdniao-instant-main`;
  const created = await instant('2202', draft({ orderCode: 'I1', intraCode: 'SFTC', notifyUrl }));
  const no = created.data.kdnOrderCode;
  assert.equal((await instant('2202', draft({ orderCode: 'I1', intraCode: 'SFTC' }))).resultCode, 2004);

  received.length = 0;
  await fetch(`${base}/_mock/instant/orders/${no}/advance?status=201`, { method: 'POST' });
  const pushed = JSON.parse(received[0].requestData);
  assert.equal(received[0].dataSign, dataSign(received[0].requestData, API_KEY));
  assert.equal(pushed.orderStatus, '201');
  assert.equal(pushed.courierInfo.courierName, '模拟骑手');

  assert.equal((await instant('2203', { kdnOrderCode: no })).data.totalFee, '2.00');
  assert.equal((await instant('2205', { kdnOrderCode: no })).data.orderStatus, '201');
  assert.equal((await instant('2204', { kdnOrderCode: no, cancelCode: 80 })).resultCode, 100);
  assert.equal((await instant('2205', { kdnOrderCode: no })).data.orderStatus, '500');
  assert.equal((await instant('2204', { kdnOrderCode: no, cancelCode: 80 })).resultCode, 2999);
  assert.equal((await instant('2205', { kdnOrderCode: 'none' })).resultCode, 2018);
});

test('instant: injected faults', async () => {
  const fault = (b) => fetch(`${base}/_mock/instant/fault`, { method: 'POST', body: JSON.stringify(b) });
  await fault({ type: '2202', code: 2002, reason: '余额不足', count: 1 });
  assert.equal((await instant('2202', draft({ orderCode: 'I2', intraCode: 'SS' }))).resultCode, 2002);
  assert.equal((await instant('2202', draft({ orderCode: 'I2', intraCode: 'SS' }))).resultCode, 100);
});
