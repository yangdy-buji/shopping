import { test, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { createMockServer } from './server.mjs';

let mock;
let base;

before(async () => {
  mock = createMockServer({ log: () => {} });
  await new Promise((resolve) => mock.server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${mock.server.address().port}`;
});

after(() => mock.close());

beforeEach(async () => {
  await call('POST', '/_mock/reset', {}, null);
});

async function call(method, path, body, key = 'k') {
  const headers = { 'content-type': 'application/json' };
  if (key) headers.authorization = `Bearer ${key}`;
  const res = await fetch(base + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body), redirect: 'manual' });
  const text = await res.text();
  return { status: res.status, headers: res.headers, json: text ? JSON.parse(text) : null };
}

const post = (extra = {}) => ({ post: 'Neck fan $24.99', platforms: ['pinterest'], mediaUrls: ['https://static.example.com/a.png'], idempotencyKey: '101', notes: 'pv:101', ...extra });

test('post, status, history, analytics and delete use Ayrshare shapes', async () => {
  const r = await call('POST', '/api/post', post({ pinterestOptions: { link: 'https://www.example.com/p/1', title: 'Fan' } }));
  assert.equal(r.status, 200);
  assert.equal(r.json.status, 'success');
  assert.equal(r.json.postIds[0].platform, 'pinterest');
  assert.ok(r.json.postIds[0].postUrl.startsWith('https://'));
  const s = await call('GET', `/api/post/${r.json.id}`);
  assert.equal(s.json.status, 'success');
  const h = await call('GET', '/api/history');
  assert.equal(h.json[0].notes, 'pv:101');
  const a = await call('POST', '/api/analytics/post', { id: r.json.id, platforms: ['pinterest'] });
  assert.equal(a.json.pinterest.analytics.impression, 1200);
  assert.equal((await call('DELETE', '/api/post', { id: r.json.id })).status, 200);
  assert.equal((await call('DELETE', '/api/post', { id: r.json.id })).json.code, 383);
  assert.equal((await call('GET', '/api/post/nope')).json.code, 221);
  const posts = await call('GET', '/_mock/posts', undefined, null);
  assert.equal(posts.json.posts.length, 1);
  assert.equal(posts.json.posts[0].link, 'https://www.example.com/p/1');
});

test('duplicate idempotency key, unlinked platform and tiktok pending', async () => {
  await call('POST', '/api/post', post());
  const dup = await call('POST', '/api/post', post());
  assert.equal(dup.status, 400);
  assert.equal(dup.json.errors[0].code, 186);
  await call('POST', '/_mock/accounts', { platforms: ['instagram'] }, null);
  const unlinked = await call('POST', '/api/post', post({ idempotencyKey: '102' }));
  assert.equal(unlinked.json.errors[0].code, 156);
  await call('POST', '/_mock/accounts', { platforms: ['tiktok'] }, null);
  const tk = await call('POST', '/api/post', post({ platforms: ['tiktok'], idempotencyKey: '103' }));
  assert.equal(tk.json.postIds[0].id, 'pending');
  assert.equal((await call('GET', `/api/post/${tk.json.id}`)).json.status, 'pending');
  assert.equal((await call('GET', `/api/post/${tk.json.id}`)).json.status, 'success');
  const u = await call('GET', '/api/user');
  assert.deepEqual(u.json.activeSocialAccounts, ['tiktok']);
});

test('auth and injected faults', async () => {
  assert.equal((await call('POST', '/api/post', post(), null)).status, 401);
  assert.equal((await call('POST', '/api/post', post(), 'bad-key')).json.code, 102);
  await call('POST', '/_mock/faults', { kind: 'ratelimit' }, null);
  assert.equal((await call('POST', '/api/post', post())).status, 429);
  await call('POST', '/_mock/faults', { kind: 'server', count: 1 }, null);
  assert.equal((await call('POST', '/api/post', post())).status, 500);
  await call('POST', '/_mock/faults', { kind: 'content' }, null);
  const c = await call('POST', '/api/post', post());
  assert.equal(c.json.errors[0].code, 230);
  await call('POST', '/_mock/faults', { kind: 'auth' }, null);
  assert.equal((await call('POST', '/api/post', post())).status, 401);
  await call('POST', '/_mock/faults', { kind: 'timeout', ms: 200 }, null);
  const t0 = Date.now();
  assert.equal((await call('POST', '/api/post', post())).status, 200);
  assert.ok(Date.now() - t0 >= 180);
  const reqs = await call('GET', '/_mock/requests', undefined, null);
  assert.ok(!JSON.stringify(reqs.json).includes('Bearer'));
});

test('connect page links the platform and redirects back', async () => {
  await call('POST', '/_mock/accounts', { platforms: [] }, null);
  const r = await call('GET', '/connect?platform=instagram&redirect=' + encodeURIComponent('https://admin.example.com/growth/accounts?linked=1'), undefined, null);
  assert.equal(r.status, 302);
  assert.equal(r.headers.get('location'), 'https://admin.example.com/growth/accounts?linked=1');
  assert.deepEqual((await call('GET', '/api/user')).json.activeSocialAccounts, ['instagram']);
});
