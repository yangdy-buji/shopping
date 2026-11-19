import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createMockServer, videosFor } from './server.mjs';

let mock;
let base;

before(async () => {
  mock = createMockServer({ log: () => {} });
  await new Promise((resolve) => mock.server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${mock.server.address().port}`;
});

after(() => mock.close());

async function call(method, path, body) {
  const res = await fetch(base + path, {
    method,
    headers: { 'content-type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  return { status: res.status, headers: res.headers, json: await res.json() };
}

test('search and videos are deterministic and shaped like YouTube Data API v3', async () => {
  const s = await call('GET', '/youtube/v3/search?part=snippet&type=video&q=neck%20fan&regionCode=US&maxResults=50&key=k');
  assert.equal(s.status, 200);
  assert.equal(s.json.items.length, videosFor('neck fan').length);
  assert.equal(s.json.items[0].id.kind, 'youtube#video');
  const again = await call('GET', '/youtube/v3/search?part=snippet&q=neck%20fan&key=k&maxResults=50');
  assert.deepEqual(again.json.items.map((i) => i.id.videoId), s.json.items.map((i) => i.id.videoId));
  const ids = s.json.items.map((i) => i.id.videoId).join(',');
  const v = await call('GET', `/youtube/v3/videos?part=statistics&id=${ids}&key=k`);
  assert.equal(v.json.items.length, s.json.items.length);
  assert.ok(Number(v.json.items[0].statistics.viewCount) >= 1000);
});

test('missing or bad key and injected faults use the official error shape', async () => {
  assert.equal((await call('GET', '/youtube/v3/search?q=x')).status, 403);
  const bad = await call('GET', '/youtube/v3/search?q=x&key=bad-key');
  assert.equal(bad.status, 400);
  assert.equal(bad.json.error.errors[0].reason, 'keyInvalid');
  await call('POST', '/_mock/fault', { status: 503, count: 1 });
  assert.equal((await call('GET', '/youtube/v3/search?q=x&key=k')).status, 503);
  assert.equal((await call('GET', '/youtube/v3/search?q=x&key=k')).status, 200);
  await call('POST', '/_mock/fault', { status: 429 });
  const limited = await call('GET', '/youtube/v3/search?q=x&key=k');
  assert.equal(limited.status, 429);
  assert.equal(limited.headers.get('retry-after'), '2');
  await call('POST', '/_mock/fault', { status: 403, reason: 'quotaExceeded' });
  assert.equal((await call('GET', '/youtube/v3/search?q=x&key=k')).json.error.errors[0].reason, 'quotaExceeded');
  await call('POST', '/_mock/reset');
  assert.equal((await call('GET', '/youtube/v3/search?q=x&key=k')).status, 200);
  const reqs = await call('GET', '/_mock/requests');
  assert.equal(reqs.json.requests.length, 1);
  assert.ok(!JSON.stringify(reqs.json).includes('key=k'));
});
