// Zernio（原 Late）本地模拟服务（平台 SPI 计划 G3，设计变更 platform-spi #740 起）：Zernio 账号开通前，备用发布接入包 publish-zernio 在
// dev / staging 与集成测试里对接它。只用 Node 22 标准库，状态在内存。接口与官方同形（错误体 {error, type, code}），只实现接入包用到的部分：
//   POST   /api/v1/posts          {content, platforms: [{platform, accountId, platformSpecificData}], mediaItems: [{type, url}], publishNow}
//                                 头 Idempotency-Key：同一键再发返回 200 与原帖（message「Post already exists (idempotent retry)」）
//   GET    /api/v1/posts/:id      {post}（不存在 404 post_not_found）
//   GET    /api/v1/analytics      ?postId=  → {posts: [{analytics: {impressions, likes, comments, shares, saves, clicks, views}}]}
//   GET    /api/v1/connect/:platform ?profileId=&redirect_url=  → {authUrl}（指向本服务的假授权页）
//   GET    /api/v1/accounts       {accounts: [{_id, platform, username, displayName}]}
// 假授权页（不是官方接口）：GET /oauth/:platform?redirect_url= 新建（或复用）该平台账号并 302 回 redirect_url?connected=&accountId=&username=。
// 控制接口：GET /_mock/health、GET /_mock/posts、GET /_mock/requests（方法、路径，不含请求头）、
// POST /_mock/faults {kind: content|ratelimit|server|auth|timeout, count, ms}、POST /_mock/accounts {accounts: [{platform, username}]}、POST /_mock/reset。
// 鉴权：缺 Authorization 或值为 Bearer bad-key 返回 401 invalid_credentials。日志只打印方法、路径与状态码。

import http from 'node:http';
import { randomBytes } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const DEFAULT_ACCOUNTS = ['pinterest', 'instagram', 'facebook', 'tiktok'].map((platform) => ({
  _id: `acc_${platform}_vsmallshop`,
  platform,
  username: 'vsmallshop',
  displayName: 'VSmall Shop',
}));

function err(status, type, code, message, extra = {}) {
  return { status, body: { error: message, type, code, ...extra } };
}

export function createMockServer(options = {}) {
  const log = options.log ?? ((line) => console.log(line));
  const publicBase = options.publicBase ?? process.env.ZERNIO_MOCK_PUBLIC_URL ?? 'http://localhost:12119';
  const state = { posts: [], requests: [], faults: [], accounts: DEFAULT_ACCOUNTS.map((a) => ({ ...a })), seq: 0 };

  function reset() {
    state.posts.length = 0;
    state.requests.length = 0;
    state.faults.length = 0;
    state.accounts = DEFAULT_ACCOUNTS.map((a) => ({ ...a }));
  }

  function takeFault() {
    const f = state.faults[0];
    if (!f) return null;
    f.count -= 1;
    if (f.count <= 0) state.faults.shift();
    return f;
  }

  function newId(prefix) {
    state.seq += 1;
    return prefix + randomBytes(6).toString('hex') + state.seq;
  }

  function view(p) {
    return { _id: p.id, content: p.content, status: p.status, publishedAt: p.publishedAt, platforms: [p.target] };
  }

  function createPost(body, key) {
    const targets = Array.isArray(body.platforms) ? body.platforms : [];
    if (typeof body.content !== 'string' || targets.length !== 1) return err(400, 'invalid_request_error', 'missing_required_field', 'content and one platform are required');
    if (key && key.length > 255) return err(400, 'invalid_request_error', 'invalid_field_value', 'Idempotency-Key too long');
    if (key) {
      const existing = state.posts.find((p) => p.key === key);
      if (existing) return { status: 200, body: { message: 'Post already exists (idempotent retry)', post: view(existing) } };
    }
    const fault = takeFault();
    if (fault && fault.kind === 'ratelimit') return { ...err(429, 'rate_limit_error', 'rate_limited', 'Rate limit exceeded', { details: { retryAfterSeconds: 7 } }), headers: { 'retry-after': '7' } };
    if (fault && fault.kind === 'server') return err(503, 'api_error', 'temporarily_unavailable', 'Temporarily unavailable');
    const t = targets[0];
    const account = state.accounts.find((a) => a._id === t.accountId && a.platform === t.platform);
    if (!account) return err(404, 'not_found', 'account_not_found', 'Account not found', { param: 'platforms[0].accountId' });
    const id = newId('post_');
    const platformPostId = newId(t.platform.slice(0, 2));
    const content = fault && fault.kind === 'content';
    const pending = !content && t.platform === 'tiktok';
    const target = content
      ? { platform: t.platform, accountId: t.accountId, status: 'failed', errorMessage: 'Content violates community guidelines', errorCategory: 'content_policy', errorSource: 'platform' }
      : pending
        ? { platform: t.platform, accountId: t.accountId, status: 'processing' }
        : { platform: t.platform, accountId: t.accountId, status: 'published', platformPostId, platformPostUrl: `https://${t.platform}.example.com/vsmallshop/${platformPostId}` };
    const p = {
      id,
      key,
      content: body.content,
      status: content ? 'failed' : pending ? 'publishing' : 'published',
      publishedAt: content || pending ? null : new Date().toISOString(),
      target,
      finalTarget: { platform: t.platform, accountId: t.accountId, status: 'published', platformPostId, platformPostUrl: `https://${t.platform}.example.com/vsmallshop/${platformPostId}` },
      mediaUrls: (body.mediaItems || []).map((m) => m.url),
      link: (t.platformSpecificData && t.platformSpecificData.link) || null,
    };
    state.posts.push(p);
    return { status: content ? 207 : 201, body: { message: content ? 'Post failed on all platforms' : 'Post created', post: view(p) } };
  }

  function getPost(id) {
    const p = state.posts.find((x) => x.id === id);
    if (!p) return err(404, 'not_found', 'post_not_found', 'Post not found');
    const out = { status: 200, body: { post: view(p) } };
    if (p.status === 'publishing') {
      p.status = 'published';
      p.publishedAt = new Date().toISOString();
      p.target = p.finalTarget;
    }
    return out;
  }

  function analytics(url) {
    const p = state.posts.find((x) => x.id === url.searchParams.get('postId'));
    if (!p) return { status: 200, body: { overview: { totalPosts: 0 }, posts: [], pagination: { page: 1, limit: 50, total: 0 } } };
    return {
      status: 200,
      body: {
        overview: { totalPosts: 1, publishedPosts: 1 },
        posts: [{ _id: p.id, platform: p.target.platform, platformPostUrl: p.target.platformPostUrl, analytics: { impressions: 800, reach: 650, likes: 33, comments: 4, shares: 2, saves: 7, clicks: 21, views: 0, engagementRate: 5.8, lastUpdated: new Date().toISOString() } }],
        pagination: { page: 1, limit: 50, total: 1 },
      },
    };
  }

  function connect(platform, url) {
    const redirect = url.searchParams.get('redirect_url') || '';
    const authUrl = `${publicBase}/oauth/${encodeURIComponent(platform)}?redirect_url=${encodeURIComponent(redirect)}`;
    return { status: 200, body: { authUrl } };
  }

  async function readJson(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const text = Buffer.concat(chunks).toString('utf8');
    return text ? JSON.parse(text) : {};
  }

  async function api(req, url) {
    const auth = req.headers.authorization || '';
    if (!auth.startsWith('Bearer ') || auth === 'Bearer bad-key') return err(401, 'authentication_error', 'invalid_credentials', 'Invalid API key');
    const p = url.pathname.slice('/api/v1'.length);
    if (req.method === 'POST' && p === '/posts') return createPost(await readJson(req), req.headers['idempotency-key']);
    if (req.method === 'GET' && p.startsWith('/posts/')) return getPost(decodeURIComponent(p.slice('/posts/'.length)));
    if (req.method === 'GET' && p === '/analytics') return analytics(url);
    if (req.method === 'GET' && p.startsWith('/connect/')) return connect(decodeURIComponent(p.slice('/connect/'.length)), url);
    if (req.method === 'GET' && p === '/accounts') return { status: 200, body: { accounts: state.accounts, pagination: { nextCursor: null } } };
    return err(404, 'not_found', 'not_found', 'Not found');
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    let out;
    let delay = 0;
    try {
      if (url.pathname === '/_mock/health') out = { status: 200, body: { status: 'ok' } };
      else if (url.pathname === '/_mock/posts') out = { status: 200, body: { posts: state.posts.map((p) => ({ id: p.id, key: p.key, platform: p.target.platform, accountId: p.target.accountId, status: p.status, text: p.content, mediaUrls: p.mediaUrls, link: p.link })) } };
      else if (url.pathname === '/_mock/requests') out = { status: 200, body: { requests: state.requests } };
      else if (url.pathname === '/_mock/reset' && req.method === 'POST') {
        reset();
        out = { status: 200, body: { reset: true } };
      } else if (url.pathname === '/_mock/faults' && req.method === 'POST') {
        const f = await readJson(req);
        state.faults.push({ kind: String(f.kind), count: f.count === undefined ? 1 : Number(f.count), ms: Number(f.ms || 3000) });
        out = { status: 200, body: { faults: state.faults } };
      } else if (url.pathname === '/_mock/accounts' && req.method === 'POST') {
        const a = await readJson(req);
        state.accounts = (Array.isArray(a.accounts) ? a.accounts : []).map((x) => ({ _id: x._id || `acc_${x.platform}_${x.username}`, platform: x.platform, username: x.username, displayName: x.displayName || x.username }));
        out = { status: 200, body: { accounts: state.accounts } };
      } else if (url.pathname.startsWith('/oauth/') && req.method === 'GET') {
        const platform = decodeURIComponent(url.pathname.slice('/oauth/'.length));
        let account = state.accounts.find((a) => a.platform === platform);
        if (!account) {
          account = { _id: `acc_${platform}_vsmallshop`, platform, username: 'vsmallshop', displayName: 'VSmall Shop' };
          state.accounts.push(account);
        }
        const redirect = url.searchParams.get('redirect_url') || '';
        if (/^https?:\/\//.test(redirect)) {
          const target = new URL(redirect);
          target.searchParams.set('connected', platform);
          target.searchParams.set('accountId', account._id);
          target.searchParams.set('username', account.username);
          res.writeHead(302, { location: target.toString() });
          res.end();
          log('GET /oauth 302');
          return;
        }
        out = { status: 200, body: { connected: platform, accountId: account._id } };
      } else if (url.pathname.startsWith('/api/v1/')) {
        state.requests.push({ method: req.method, path: url.pathname, at: new Date().toISOString() });
        if (state.requests.length > 1000) state.requests.shift();
        if (req.method === 'POST' && url.pathname === '/api/v1/posts' && state.faults[0]) {
          const f = state.faults[0];
          if (f.kind === 'auth') {
            takeFault();
            out = err(401, 'authentication_error', 'invalid_credentials', 'Invalid API key');
          } else if (f.kind === 'timeout') {
            takeFault();
            delay = f.ms;
          }
        }
        if (!out) out = await api(req, url);
      } else out = err(404, 'not_found', 'not_found', 'Not found');
    } catch (e) {
      out = err(400, 'invalid_request_error', 'invalid_json_body', 'Malformed request');
    }
    const send = () => {
      res.writeHead(out.status, { 'content-type': 'application/json; charset=utf-8', ...(out.headers || {}) });
      res.end(JSON.stringify(out.body));
      log(`${req.method} ${url.pathname} ${out.status}`);
    };
    if (delay > 0) setTimeout(send, delay);
    else send();
  });
  return { server, state, close: () => server.close() };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.PORT || 12119);
  const { server } = createMockServer();
  server.listen(port, '0.0.0.0', () => console.log(`zernio-mock listening on :${port}`));
  for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => server.close(() => process.exit(0)));
}
