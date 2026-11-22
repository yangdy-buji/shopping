// cj-mock 的接口、控制端点与签名测试（node:test，无第三方依赖）：node --test deploy/docker/cj-mock/
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { createHmac } from 'node:crypto';
import { createMockServer, signWebhook } from './server.mjs';

const OPEN_ID = 'test-open-id';
const API_KEY = 'test-api-key';
const received = [];
let receiver;
let mock;
let base;
let token;

function listen(server) {
  return new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve(server.address().port)));
}

before(async () => {
  receiver = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      received.push({ headers: req.headers, raw: Buffer.concat(chunks), url: req.url });
      res.writeHead(200, { 'Content-Type': 'application/json' }).end('{"code":200}');
    });
  });
  const rport = await listen(receiver);
  mock = createMockServer({
    apiKey: API_KEY,
    openId: OPEN_ID,
    webhookUrl: `http://127.0.0.1:${rport}/webhooks/supply/cj/cj-main`,
    balance: 100,
    log: () => {},
  });
  base = `http://127.0.0.1:${await listen(mock.server)}`;
  token = (await cj('POST', 'authentication/getAccessToken', { apiKey: API_KEY }, { auth: false })).data.accessToken;
});

after(async () => {
  await mock.close();
  await new Promise((r) => receiver.close(r));
});

async function cj(method, op, body, { auth = true } = {}) {
  const headers = {};
  if (auth) headers['CJ-Access-Token'] = token;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const res = await fetch(`${base}/api2.0/v1/${op}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const json = await res.json();
  return { http: res.status, ...json };
}

async function ctl(method, path, body) {
  const res = await fetch(base + path, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  return { status: res.status, json: await res.json() };
}

let seq = 0;
function orderBody(extra = {}) {
  seq += 1;
  return {
    orderNumber: `PO-NODE-${Date.now()}-${seq}`,
    shippingCountryCode: 'US',
    shippingCountry: 'United States',
    shippingProvince: 'CA',
    shippingCity: 'Ontario',
    shippingZip: '91761',
    shippingCustomerName: 'Jane Roe',
    shippingAddress: '1 Main St',
    logisticName: 'USPS+',
    fromCountryCode: 'US',
    shopLogisticsType: 2,
    products: [{ vid: 'CJV-MUG-BLUE', quantity: 2, storeLineItemId: '1' }],
    ...extra,
  };
}

async function placeUnpaid(extra) {
  const body = orderBody(extra);
  const created = await cj('POST', 'shopping/order/createOrderV3', body);
  assert.equal(created.code, 200);
  const id = created.data.orderId;
  assert.equal((await cj('POST', 'shopping/order/addCart', { cjOrderIdList: [id] })).data.successCount, 1);
  const confirmed = await cj('POST', 'shopping/order/addCartConfirm', { cjOrderIdList: [id] });
  const parent = await cj('POST', 'shopping/order/saveGenerateParentOrder', { shipmentOrderId: confirmed.data.shipmentsId });
  return { number: body.orderNumber, id, shipmentsId: confirmed.data.shipmentsId, parent: parent.data };
}

test('token: wrong key rejected, same token within 24 hours, 180-day expiry', async () => {
  const bad = await cj('POST', 'authentication/getAccessToken', { apiKey: 'nope' }, { auth: false });
  assert.equal(bad.code, 1600001);
  const again = await cj('POST', 'authentication/getAccessToken', { apiKey: API_KEY }, { auth: false });
  assert.equal(again.data.accessToken, token);
  assert.ok(new Date(again.data.accessTokenExpiryDate).getTime() - Date.now() > 170 * 24 * 3600 * 1000);
  assert.equal((await cj('GET', 'setting/get', undefined, { auth: false })).code, 1600001);
});

test('catalog: search, detail with variants, stock and freight', async () => {
  const list = await cj('GET', 'product/listV2?keyWord=lamp&page=1&size=20&countryCode=US&verifiedWarehouse=1');
  assert.equal(list.data.content[0].productList[0].id, 'CJP-LAMP-001');
  const p = await cj('GET', 'product/query?pid=CJP-LAMP-001');
  assert.equal(p.data.variants.length, 2);
  assert.equal(p.data.variants[0].variantWeight, 480);
  assert.equal((await cj('GET', 'product/stock/queryByVid?vid=CJV-LAMP-W')).data[0].cjInventoryNum, 100);
  const quote = await cj('POST', 'logistic/freightCalculate', { startCountryCode: 'US', endCountryCode: 'US', products: [{ vid: 'CJV-MUG-BLUE', quantity: 2 }] });
  assert.deepEqual(quote.data.map((q) => q.logisticName), ['USPS+', 'CJPacket US', 'CJPacket Slow']);
  assert.equal(quote.data[0].logisticAging, '2-5');
  assert.equal((await cj('GET', 'product/getCategory')).code, 200);
});

test('order flow: four steps, duplicate number echoes, pay deducts the wallet, lookup by number', async () => {
  const o = await placeUnpaid();
  assert.equal(o.parent.paymentInformation.payableAmount, '12.24');
  const dup = await cj('POST', 'shopping/order/createOrderV3', orderBody({ orderNumber: o.number }));
  assert.equal(dup.code, 1603003);
  assert.equal(dup.data.orderId, o.id);
  assert.equal(dup.data.orderStatus, 'UNPAID');
  // 重放的确认与父单返回同样的值
  assert.equal((await cj('POST', 'shopping/order/addCartConfirm', { cjOrderIdList: [o.id] })).data.shipmentsId, o.shipmentsId);
  assert.equal((await cj('POST', 'shopping/order/saveGenerateParentOrder', { shipmentOrderId: o.shipmentsId })).data.payId, o.parent.payId);
  assert.equal((await cj('DELETE', `shopping/order/deleteOrder?orderId=${o.id}`)).code, 1603002);
  const before = Number((await cj('GET', 'shopping/pay/getBalance')).data.amount);
  assert.equal((await cj('POST', 'shopping/pay/payBalanceV2', { shipmentOrderId: o.shipmentsId, payId: o.parent.payId })).code, 200);
  const after = Number((await cj('GET', 'shopping/pay/getBalance')).data.amount);
  assert.equal(Math.round((before - after) * 100), 1224);
  const detail = await cj('GET', `shopping/order/getOrderDetail?orderId=${o.id}`);
  assert.equal(detail.data.orderStatus, 'UNSHIPPED');
  assert.equal(detail.data.subStatus, 'PENDING');
  assert.equal(detail.data.orderAmount, '12.24');
  const list = await cj('GET', `shopping/order/list?orderNumber=${o.number}`);
  assert.equal(list.data.list[0].orderId, o.id);
  assert.equal((await cj('GET', 'shopping/order/list?orderNumber=NONE')).data.list.length, 0);
  const batch = await cj('POST', 'shopping/order/getOrderDetailBatch', { orderIds: [o.id, 'CJ-NOPE'] });
  assert.equal(batch.data.length, 1);
  const reqs = (await ctl('GET', '/_mock/requests')).json.requests.filter((r) => r.orderNumber === o.number);
  assert.equal(reqs.length, 2);
  assert.ok(!JSON.stringify(reqs).includes('Jane'));
});

test('insufficient balance and out-of-stock interception', async () => {
  await ctl('POST', '/_mock/wallet', { balance: 1 });
  const o = await placeUnpaid();
  assert.equal((await cj('POST', 'shopping/pay/payBalanceV2', { shipmentOrderId: o.shipmentsId })).code, 1604000);
  await ctl('POST', '/_mock/wallet', { balance: 500 });
  await ctl('POST', '/_mock/stock/CJV-SOCK-M', { quantity: 0 });
  const created = await cj('POST', 'shopping/order/createOrderV3', orderBody({ products: [{ vid: 'CJV-SOCK-M', quantity: 1 }] }));
  const cart = await cj('POST', 'shopping/order/addCart', { cjOrderIdList: [created.data.orderId] });
  assert.equal(cart.data.successCount, 0);
  assert.equal(cart.data.interceptOrders[0].interceptReason[0].interceptReasonCode, 'OUT_OF_STOCK');
  assert.equal((await cj('DELETE', `shopping/order/deleteOrder?orderId=${created.data.orderId}`)).code, 200);
  await ctl('POST', '/_mock/stock/CJV-SOCK-M', { quantity: 100 });
});

test('wallet billing history pages the txns and injected txns replace by id (S9)', async () => {
  const added = (await ctl('POST', '/_mock/wallet/txns', { id: 'TXN-S9-A', type: 'PAY', amount: -3.5, orderId: 'CJ-S9' })).json.txn;
  assert.equal(added.amount, '-3.50');
  await ctl('POST', '/_mock/wallet/txns', { id: 'TXN-S9-A', type: 'PAY', amount: -4, orderId: 'CJ-S9' });
  const now = Date.now();
  const all = [];
  for (let page = 1; page < 50; page++) {
    const r = await cj('GET', `wallet/billingHistory?startTime=${now - 60000}&endTime=${now + 60000}&pageNum=${page}&pageSize=1`);
    assert.equal(r.code, 200);
    all.push(...r.data.list);
    if (page * 1 >= r.data.total) break;
  }
  const mine = all.filter((t) => t.id === 'TXN-S9-A');
  assert.equal(mine.length, 1);
  assert.equal(mine[0].amount, '-4.00');
  assert.equal(mine[0].orderId, 'CJ-S9');
});

test('advance to shipped pushes signed ORDER and LOGISTIC webhooks', async () => {
  const o = await placeUnpaid();
  await cj('POST', 'shopping/pay/payBalanceV2', { shipmentOrderId: o.shipmentsId });
  received.length = 0;
  await ctl('POST', `/_mock/orders/${o.number}/advance`); // PENDING → PROCESSING
  const shipped = await ctl('POST', `/_mock/orders/${o.number}/advance`);
  assert.equal(shipped.json.order.orderStatus, 'SHIPPED');
  assert.ok(shipped.json.order.trackNumber);
  assert.equal(received.length, 3);
  for (const r of received) {
    const expected = createHmac('sha256', OPEN_ID).update(r.raw).digest('base64');
    assert.equal(r.headers.sign, expected);
    assert.equal(r.headers.sign, signWebhook(OPEN_ID, r.raw));
  }
  const last = JSON.parse(received[2].raw.toString('utf8'));
  assert.equal(last.type, 'LOGISTIC');
  assert.equal(last.params.storeOrderNumbers[0], o.number);
  const recorded = (await ctl('GET', '/_mock/webhooks')).json.webhooks.at(-1);
  assert.equal(recorded.sign, signWebhook(OPEN_ID, Buffer.from(recorded.body, 'utf8')));
});

test('split, tracking replacement and id change', async () => {
  const o = await placeUnpaid();
  await cj('POST', 'shopping/pay/payBalanceV2', { shipmentOrderId: o.shipmentsId });
  const split = await ctl('POST', `/_mock/orders/${o.number}/split`);
  assert.equal(split.json.parts.length, 2);
  const [a, b] = split.json.parts.map((x) => x.orderId);
  assert.notEqual(a, o.id);
  // 原单不报取消
  assert.equal((await cj('GET', `shopping/order/getOrderDetail?orderId=${o.id}`)).data.orderStatus, 'UNSHIPPED');
  await ctl('POST', `/_mock/orders/${o.number}/advance?orderId=${b}`, { to: 'SHIPPED' });
  const shippedB = (await cj('GET', `shopping/order/getOrderDetail?orderId=${b}`)).data;
  assert.equal(shippedB.orderStatus, 'SHIPPED');
  const replaced = await ctl('POST', `/_mock/orders/${o.number}/tracking?orderId=${b}`, { trackNumber: 'NEW-TRACK-1' });
  assert.equal(replaced.json.previous, shippedB.trackNumber);
  const hist = await cj('POST', 'logistic/getOrderTrackHistory', { trackNumbers: [shippedB.trackNumber] });
  assert.equal(hist.data[0].currentTrackNumber, 'NEW-TRACK-1');
  const msg = JSON.parse((await ctl('GET', '/_mock/webhooks')).json.webhooks.at(-1).body);
  assert.equal(msg.params.oldTrackingNumber, shippedB.trackNumber);

  const changed = await ctl('POST', `/_mock/orders/${o.number}/change-id?orderId=${a}`);
  assert.equal(changed.json.previous, a);
  const newId = changed.json.order.orderId;
  assert.notEqual(newId, a);
  assert.equal((await cj('GET', `shopping/order/getOrderDetail?orderId=${a}`)).data.orderId, newId);
  const orderMsg = JSON.parse((await ctl('GET', '/_mock/webhooks')).json.webhooks.at(-1).body);
  assert.equal(orderMsg.params.originalOrderId, a);
  assert.equal(orderMsg.params.cjOrderId, newId);
});

test('faults: 429, quota, suspended, 500, drop and timeout after create', async () => {
  for (const [kind, http, code] of [['429', 429, 1600200], ['1600201', 200, 1600201], ['1600014', 200, 1600014], ['500', 500, 1600000]]) {
    await ctl('POST', '/_mock/faults', { kind, path: 'getBalance' });
    const r = await cj('GET', 'shopping/pay/getBalance');
    assert.equal(r.http, http);
    assert.equal(r.code, code);
  }
  assert.equal((await cj('GET', 'shopping/pay/getBalance')).code, 200);
  assert.equal((await ctl('POST', '/_mock/faults', { kind: 'bogus' })).status, 400);

  await ctl('POST', '/_mock/faults', { kind: 'drop', path: 'createOrderV3' });
  const body = orderBody();
  await assert.rejects(cj('POST', 'shopping/order/createOrderV3', body));
  assert.equal((await cj('GET', `shopping/order/list?orderNumber=${body.orderNumber}`)).data.list.length, 0);

  await ctl('POST', '/_mock/faults', { kind: 'timeout', path: 'createOrderV3', delayMs: 300 });
  const late = orderBody();
  await assert.rejects(cj('POST', 'shopping/order/createOrderV3', late));
  assert.equal((await cj('GET', `shopping/order/list?orderNumber=${late.orderNumber}`)).data.list.length, 1);
});

test('webhook/set overrides the callback; disputes round trip', async () => {
  assert.equal((await cj('POST', 'webhook/set', { order: { type: 'ENABLE', callbackUrls: ['http://127.0.0.1:9/x'] } })).code, 200);
  assert.equal((await ctl('GET', '/_mock/webhooks')).json.callbacks.order, 'http://127.0.0.1:9/x');
  await cj('POST', 'webhook/set', { order: { type: 'CANCEL' } });
  const o = await placeUnpaid();
  const opts = await cj('POST', 'disputes/disputeConfirmInfo', { orderId: o.id, productInfoList: [] });
  assert.deepEqual(opts.data.expectResultOptionList, ['1', '2']);
  const id = (await cj('POST', 'disputes/create', { orderId: o.id, businessDisputeId: 'AS-1', expectType: 1, refundType: 1 })).data;
  assert.equal((await cj('POST', 'disputes/create', { orderId: o.id, businessDisputeId: 'AS-1' })).code, 1607006);
  assert.equal((await cj('GET', `disputes/getDisputeDetail?disputeId=${id}`)).data.businessDisputeId, 'AS-1');
  assert.equal((await cj('POST', 'disputes/cancel', { orderId: o.id, disputeId: id })).code, 200);
  assert.equal((await cj('GET', `disputes/getDisputeList?orderId=${o.id}`)).data.list[0].status, 'CANCELLED');
});

test('freight surcharge: orders cost more than the quote until reset', async () => {
  assert.equal((await ctl('POST', '/_mock/freight', { surcharge: 1.5 })).json.surcharge, '1.50');
  const quote = await cj('POST', 'logistic/freightCalculate', { startCountryCode: 'US', endCountryCode: 'US', products: [{ vid: 'CJV-MUG-BLUE', quantity: 2 }] });
  assert.equal(quote.data[0].totalPostageFee, 6.04);
  const o = await placeUnpaid();
  assert.equal(o.parent.paymentInformation.payableAmount, '13.74');
  assert.equal(o.parent.paymentInformation.freight, '7.54');
  assert.equal((await cj('GET', `shopping/order/getOrderDetail?orderId=${o.id}`)).data.postageAmount, '7.54');
  assert.equal((await ctl('DELETE', '/_mock/freight')).json.surcharge, '0.00');
  assert.equal((await placeUnpaid()).parent.paymentInformation.payableAmount, '12.24');
});

test('variant delist and price change push signed VARIANT webhooks', async () => {
  received.length = 0;
  const delist = await ctl('POST', '/_mock/variants/CJV-LAMP-B/delist');
  assert.equal(delist.json.pid, 'CJP-LAMP-001');
  const price = await ctl('POST', '/_mock/variants/CJV-LAMP-W/price', { price: 7.68 });
  assert.equal(price.json.price, '7.68');
  assert.equal((await ctl('POST', '/_mock/variants/CJV-NOPE/delist')).status, 404);
  assert.equal((await ctl('POST', '/_mock/variants/CJV-LAMP-W/price', { price: 0 })).status, 400);
  assert.equal(received.length, 2);
  const [d, p] = received.map((r) => JSON.parse(r.raw.toString('utf8')));
  assert.equal(d.type, 'VARIANT');
  assert.equal(d.messageType, 'DELETE');
  assert.deepEqual([d.params.pid, d.params.vid], ['CJP-LAMP-001', 'CJV-LAMP-B']);
  assert.equal(p.messageType, 'UPDATE');
  assert.equal(p.params.variantSellPrice, '7.68');
  assert.equal(received[1].headers.sign, signWebhook(OPEN_ID, received[1].raw));
  const variants = (await cj('GET', 'product/variant/query?pid=CJP-LAMP-001')).data;
  assert.equal(variants.find((v) => v.vid === 'CJV-LAMP-W').variantSellPrice, '7.68');
  await ctl('POST', '/_mock/variants/CJV-LAMP-W/price', { price: 6.4 });
});
