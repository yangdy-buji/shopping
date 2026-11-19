// posthog-mock 的接口测试（node:test，无第三方依赖）：node --test deploy/docker/posthog-mock/test.mjs
import { test, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { createMockServer, computeFunnel } from './server.mjs';

const KEY = 'phc_mock_project_key';
const PERSONAL = 'phx_mock_personal_key';
let mock;
let base;

before(async () => {
  mock = createMockServer({ log: () => {}, projectKey: KEY, personalKey: PERSONAL });
  await new Promise((resolve) => mock.server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${mock.server.address().port}`;
});

after(() => mock.close());

beforeEach(async () => {
  await fetch(base + '/_received', { method: 'DELETE' });
  await call('POST', '/_mock/fault', { count: 0 });
});

async function call(method, path, body, headers = { 'content-type': 'application/json' }) {
  const res = await fetch(base + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await res.text();
  return { status: res.status, headers: res.headers, json: () => JSON.parse(text) };
}

const ev = (event, distinct_id, timestamp, uuid, properties = {}) => ({ event, distinct_id, timestamp, uuid, properties });

test('batch capture stores events and dedupes by uuid', async () => {
  const batch = [
    ev('cart_item_added', 'u_1', '2026-11-19T08:00:00.000Z', '00000000-0000-4000-8000-000000000001', { $lib: 'vsmall-server', quantity: 2 }),
    ev('order_paid', 'u_1', '2026-11-19T08:05:00.000Z', '00000000-0000-4000-8000-000000000002'),
  ];
  assert.equal((await call('POST', '/batch/', { api_key: KEY, batch })).status, 200);
  assert.equal((await call('POST', '/batch/', { api_key: KEY, batch })).status, 200);
  const all = (await call('GET', '/_received')).json();
  assert.equal(all.count, 2);
  assert.equal(all.events[0].lib, 'vsmall-server');
  assert.equal(all.events[0].properties.quantity, 2);
  const only = (await call('GET', '/_received?event=order_paid')).json();
  assert.equal(only.count, 1);
  assert.equal(only.events[0].distinct_id, 'u_1');
});

test('single-event paths accept text/plain bodies', async () => {
  for (const p of ['/capture/', '/e/', '/i/v0/e/']) {
    const r = await call('POST', p, { api_key: KEY, event: 'product_viewed', distinct_id: 'aid' + p.length, properties: { product_id: '1' } }, { 'content-type': 'text/plain;charset=UTF-8' });
    assert.equal(r.status, 200, p);
  }
  assert.equal((await call('GET', '/_received')).json().count, 3);
});

test('wrong api key is 401 and bad body is 400', async () => {
  assert.equal((await call('POST', '/batch/', { api_key: 'nope', batch: [ev('x', 'a')] })).status, 401);
  const r = await fetch(base + '/batch/', { method: 'POST', body: 'not json' });
  assert.equal(r.status, 400);
  assert.equal((await call('POST', '/batch/', { api_key: KEY, batch: [{ event: 'x' }] })).status, 400);
  assert.equal((await call('GET', '/_received')).json().count, 0);
});

test('fault injection returns the status N times, 429 with retry-after', async () => {
  await call('POST', '/_mock/fault', { status: 429, count: 2 });
  const body = { api_key: KEY, batch: [ev('order_paid', 'u_2')] };
  const a = await call('POST', '/batch/', body);
  assert.equal(a.status, 429);
  assert.equal(a.headers.get('retry-after'), '2');
  assert.equal((await call('POST', '/batch/', body)).status, 429);
  assert.equal((await call('POST', '/batch/', body)).status, 200);
  await call('POST', '/_mock/fault', { status: 503, count: 1 });
  assert.equal((await call('GET', '/_mock/fault')).json().count, 1);
  assert.equal((await call('POST', '/batch/', body)).status, 503);
});

test('funnel query merges identified persons and respects order', async () => {
  const batch = [
    ev('session_started', 'aid-a', '2026-11-19T08:00:00.000Z', 'f1'),
    ev('product_viewed', 'aid-a', '2026-11-19T08:01:00.000Z', 'f2'),
    ev('$identify', 'u_10', '2026-11-19T08:02:00.000Z', 'f3', { $anon_distinct_id: 'aid-a' }),
    ev('cart_item_added', 'u_10', '2026-11-19T08:03:00.000Z', 'f4'),
    ev('cart_item_added', 'u_10', '2026-11-19T08:03:30.000Z', 'f4b'),
    // 顺序错误：先加购再到达，只算到第 1 步
    ev('cart_item_added', 'aid-b', '2026-11-19T08:00:00.000Z', 'f5'),
    ev('session_started', 'aid-b', '2026-11-19T08:10:00.000Z', 'f6'),
    // 区间外
    ev('session_started', 'aid-c', '2026-11-10T08:00:00.000Z', 'f7'),
  ];
  await call('POST', '/batch/', { api_key: KEY, batch });
  const q = {
    query: {
      kind: 'FunnelsQuery',
      series: ['session_started', 'product_viewed', 'cart_item_added'].map((event) => ({ kind: 'EventsNode', event })),
      dateRange: { date_from: '2026-11-18', date_to: '2026-11-19' },
    },
  };
  const unauth = await call('POST', '/api/projects/1/query/', q);
  assert.equal(unauth.status, 401);
  const r = await call('POST', '/api/projects/1/query/', q, { 'content-type': 'application/json', authorization: `Bearer ${PERSONAL}` });
  assert.equal(r.status, 200);
  assert.deepEqual(
    r.json().results.map((s) => [s.action_id, s.order, s.count]),
    [
      ['session_started', 0, 2],
      ['product_viewed', 1, 1],
      ['cart_item_added', 2, 1],
    ],
  );
  const bad = await call('POST', '/api/projects/1/query/', { query: { kind: 'TrendsQuery' } }, { 'content-type': 'application/json', authorization: `Bearer ${PERSONAL}` });
  assert.equal(bad.status, 400);
});

test('computeFunnel without date range counts everything', () => {
  const r = computeFunnel([ev('a', 'p', '2020-01-01T00:00:00Z'), ev('b', 'p', '2020-01-02T00:00:00Z')], ['a', 'b'], undefined, undefined);
  assert.deepEqual(r.map((s) => s.count), [1, 1]);
});

test('CORS preflight and headers', async () => {
  const pre = await fetch(base + '/batch/', { method: 'OPTIONS', headers: { origin: 'http://localhost:8000', 'access-control-request-method': 'POST' } });
  assert.equal(pre.status, 204);
  assert.equal(pre.headers.get('access-control-allow-origin'), '*');
  assert.match(pre.headers.get('access-control-allow-headers'), /Content-Type/);
  const r = await call('POST', '/batch/', { api_key: KEY, batch: [ev('x', 'y')] });
  assert.equal(r.headers.get('access-control-allow-origin'), '*');
});

test('healthz', async () => {
  assert.equal((await call('GET', '/healthz')).status, 200);
});
