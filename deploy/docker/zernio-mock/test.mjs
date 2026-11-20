import { test, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { createMockServer } from './server.mjs';

let mock;
let base;

before(async () => {
  mock = createMockServer({ log: () => {}, publicBase: 'http://zernio.test' });
  await new Promise((resolve) => mock.server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${mock.server.address().port}`;
});

after(() => mock.close());

beforeEach(async () => {
  await call('POST', '/_mock/reset', {}, null);
});

async function call(method, path, body, key = 'k', headers = {}) {
  const h = { 'content-type': 'application/json', ...headers };
  if (key) h.authorization = `Bearer ${key}`;
  const res = await fetch(base + path, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body), redirect: 'manual' });
  const text = await res.text();
  return { status: res.status, headers: res.headers, json: text ? JSON.parse(text) : null };
}

const post = (platform = 'instagram') => ({ content: 'Neck fan', publishNow: true, mediaItems: [{ type: 'image', url: 'https://static.example.com/a.png' }], platforms: [{ platform, accountId: `acc_${platform}_vsmallshop` }] });

test('idempotent create, get and analytics', async () => {
  const a = await call('POST', '/api/v1/posts', post(), 'k', { 'idempotency-key': '201' });
  assert.equal(a.status, 201);
  assert.equal(a.json.post.status, 'published');
  assert.ok(a.json.post.platforms[0].platformPostUrl.startsWith('https://'));
  const b = await call('POST', '/api/v1/posts', post(), 'k', { 'idempotency-key': '201' });
  assert.equal(b.status, 200);
  assert.equal(b.json.post._id, a.json.post._id);
  assert.equal((await call('GET', `/api/v1/posts/${a.json.post._id}`)).json.post.status, 'published');
  const an = await call('GET', `/api/v1/analytics?postId=${a.json.post._id}`);
  assert.equal(an.json.posts[0].analytics.impressions, 800);
  assert.equal((await call('GET', '/_mock/posts', undefined, null)).json.posts.length, 1);
  assert.equal((await call('GET', '/api/v1/posts/nope')).json.code, 'post_not_found');
});

test('unknown account, tiktok processing and content failure', async () => {
  const bad = await call('POST', '/api/v1/posts', { ...post(), platforms: [{ platform: 'instagram', accountId: 'acc_x' }] });
  assert.equal(bad.status, 404);
  assert.equal(bad.json.code, 'account_not_found');
  const tk = await call('POST', '/api/v1/posts', post('tiktok'), 'k', { 'idempotency-key': '202' });
  assert.equal(tk.json.post.status, 'publishing');
  assert.equal((await call('GET', `/api/v1/posts/${tk.json.post._id}`)).json.post.status, 'publishing');
  assert.equal((await call('GET', `/api/v1/posts/${tk.json.post._id}`)).json.post.status, 'published');
  await call('POST', '/_mock/faults', { kind: 'content' }, null);
  const c = await call('POST', '/api/v1/posts', post(), 'k', { 'idempotency-key': '203' });
  assert.equal(c.status, 207);
  assert.equal(c.json.post.platforms[0].errorCategory, 'content_policy');
});

test('auth, rate limit, server error and timeout', async () => {
  assert.equal((await call('POST', '/api/v1/posts', post(), null)).status, 401);
  assert.equal((await call('POST', '/api/v1/posts', post(), 'bad-key')).json.code, 'invalid_credentials');
  await call('POST', '/_mock/faults', { kind: 'ratelimit' }, null);
  const r = await call('POST', '/api/v1/posts', post());
  assert.equal(r.status, 429);
  assert.equal(r.headers.get('retry-after'), '7');
  await call('POST', '/_mock/faults', { kind: 'server' }, null);
  assert.equal((await call('POST', '/api/v1/posts', post())).status, 503);
  await call('POST', '/_mock/faults', { kind: 'auth' }, null);
  assert.equal((await call('POST', '/api/v1/posts', post())).status, 401);
  await call('POST', '/_mock/faults', { kind: 'timeout', ms: 200 }, null);
  const t0 = Date.now();
  assert.equal((await call('POST', '/api/v1/posts', post())).status, 201);
  assert.ok(Date.now() - t0 >= 180);
  assert.ok(!JSON.stringify((await call('GET', '/_mock/requests', undefined, null)).json).includes('Bearer'));
});

test('connect gives an auth url whose page redirects back with the account', async () => {
  await call('POST', '/_mock/accounts', { accounts: [] }, null);
  const c = await call('GET', '/api/v1/connect/pinterest?profileId=p1&redirect_url=' + encodeURIComponent('https://admin.example.com/growth/accounts'));
  assert.ok(c.json.authUrl.startsWith('http://zernio.test/oauth/pinterest'));
  const page = await call('GET', new URL(c.json.authUrl).pathname + new URL(c.json.authUrl).search, undefined, null);
  assert.equal(page.status, 302);
  const back = new URL(page.headers.get('location'));
  assert.equal(back.searchParams.get('connected'), 'pinterest');
  assert.equal(back.searchParams.get('accountId'), 'acc_pinterest_vsmallshop');
  const list = await call('GET', '/api/v1/accounts');
  assert.equal(list.json.accounts.length, 1);
});
