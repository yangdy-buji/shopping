// Ayrshare 本地模拟服务（平台 SPI 计划 G3，设计变更 platform-spi #740 起）：Ayrshare 账号开通前，发布接入包 publish-ayrshare 在 dev / staging
// 与集成测试里对接它。只用 Node 22 标准库，状态（帖子、已连接账号、请求记录、故障）在内存。接口与官方同形（字段名、错误体
// {status: "error", code, message, errors: [{action, status, code, message, platform}]}），只实现接入包用到的部分：
//   POST   /api/post            {post, platforms[], mediaUrls[], idempotencyKey, notes, pinterestOptions, tikTokOptions}
//   GET    /api/post/:id        帖子状态（不存在 400 code 221）
//   DELETE /api/post            {id}（已删除 400 code 383）
//   GET    /api/history         最近的帖子（含 notes，接入包「先查后发」用）
//   POST   /api/analytics/post  {id, platforms[]}
//   GET    /api/user            activeSocialAccounts、displayNames
// 假授权页（不是官方接口；Premium 档在 Ayrshare 后台连接账号）：GET /connect?platform=&redirect= 把该平台标为已连接并 302 回 redirect。
// 控制接口：GET /_mock/health、GET /_mock/posts（帖子，含幂等键与平台）、GET /_mock/requests（方法、路径，不含请求头）、
// POST /_mock/faults {kind: content|ratelimit|server|auth|timeout, count, ms}（之后 count 次发帖返回该故障，缺省 1 次）、
// POST /_mock/accounts {platforms: [...]}（替换已连接的平台）、POST /_mock/reset。
// 鉴权：缺 Authorization 或值为 Bearer bad-key 返回 401 code 102。重复的 idempotencyKey 返回 400 code 186（真实服务的码未核实，待账号到位后复演）。
// 日志只打印方法、路径与状态码，不打印请求头与正文。

import http from 'node:http';
import { randomBytes } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const ALL = ['pinterest', 'instagram', 'facebook', 'tiktok'];

function err(status, code, message, platform) {
  const e = { action: 'post', status: 'error', code, message };
  if (platform) e.platform = platform;
  return { status, body: { status: 'error', code, message, errors: [e] } };
}

export function createMockServer(options = {}) {
  const log = options.log ?? ((line) => console.log(line));
  const state = { posts: [], requests: [], faults: [], linked: new Set(ALL), seq: 0 };

  function reset() {
    state.posts.length = 0;
    state.requests.length = 0;
    state.faults.length = 0;
    state.linked = new Set(ALL);
  }

  function takeFault() {
    const f = state.faults[0];
    if (!f) return null;
    f.count -= 1;
    if (f.count <= 0) state.faults.shift();
    return f;
  }

  function id(prefix) {
    state.seq += 1;
    return prefix + randomBytes(6).toString('hex') + state.seq;
  }

  function view(p) {
    return {
      id: p.id,
      status: p.status,
      post: p.post,
      platforms: [p.platform],
      notes: p.notes,
      created: p.created,
      postIds: p.status === 'deleted' ? [] : [p.postId],
      errors: [],
    };
  }

  function createPost(body) {
    const platforms = Array.isArray(body.platforms) ? body.platforms : [];
    if (typeof body.post !== 'string' || platforms.length !== 1) return err(400, 101, 'Missing or invalid parameters.');
    const platform = platforms[0];
    const fault = takeFault();
    if (fault && fault.kind === 'ratelimit') return { ...err(429, 429, 'Too many requests.'), headers: { 'x-ratelimit-max': '300', 'x-ratelimit-count': '300' } };
    if (fault && fault.kind === 'server') return err(500, 500, 'Internal error.');
    if (!state.linked.has(platform)) return err(400, 156, `The ${platform} account is not linked.`, platform);
    const key = body.idempotencyKey;
    if (key && state.posts.some((p) => p.key === key)) return err(400, 186, 'Duplicate idempotency key.', platform);
    if (fault && fault.kind === 'content') return err(400, 230, 'Post rejected by the network: content violates the platform policy.', platform);
    const isPending = platform === 'tiktok';
    const ayrId = id('ayr');
    const platformId = id(platform.slice(0, 2));
    const postUrl = `https://${platform}.example.com/vsmall/${platformId}`;
    const p = {
      id: ayrId,
      key,
      notes: body.notes || '',
      platform,
      post: body.post,
      mediaUrls: body.mediaUrls || [],
      link: (body.pinterestOptions && body.pinterestOptions.link) || null,
      status: isPending ? 'pending' : 'success',
      postId: isPending
        ? { status: 'pending', platform, id: 'pending' }
        : { status: 'success', platform, id: platformId, postUrl },
      finalId: { status: 'success', platform, id: platformId, postUrl },
      created: new Date().toISOString(),
    };
    state.posts.push(p);
    return { status: 200, body: { status: 'success', id: ayrId, errors: [], postIds: [p.postId], post: body.post } };
  }

  function getPost(postId) {
    const p = state.posts.find((x) => x.id === postId);
    if (!p) return err(400, 221, 'History not found.');
    if (p.status === 'pending') {
      // 异步发布：第一次查询后完成
      p.status = 'success';
      p.postId = p.finalId;
      return { status: 200, body: { ...view(p), status: 'pending', postIds: [{ status: 'pending', platform: p.platform, id: 'pending' }] } };
    }
    return { status: 200, body: view(p) };
  }

  function deletePost(body) {
    const p = state.posts.find((x) => x.id === body.id);
    if (!p) return err(400, 114, 'Id not found.');
    if (p.status === 'deleted') return err(400, 383, 'Post already deleted.');
    p.status = 'deleted';
    return { status: 200, body: { status: 'success', id: p.id, [p.platform]: { action: 'delete', status: 'success', id: p.postId.id } } };
  }

  function analytics(body) {
    const p = state.posts.find((x) => x.id === body.id);
    if (!p) return err(400, 221, 'History not found.');
    const a = {
      pinterest: { impression: 1200, save: 30, pinClick: 45, outboundClick: 18 },
      instagram: { viewsCount: 900, reachCount: 700, likeCount: 40, commentsCount: 5, savedCount: 9, sharesCount: 3 },
      facebook: { mediaView: 600, likeCount: 20, commentsCount: 2, sharesCount: 1, reactions: { like: 20 } },
      tiktok: { videoViews: 3000, likeCount: 150, commentsCount: 12, shareCount: 8 },
    }[p.platform] || {};
    return { status: 200, body: { status: 'success', id: p.id, [p.platform]: { id: p.postId.id, postUrl: p.postId.postUrl, analytics: a, lastUpdated: new Date().toISOString() } } };
  }

  function user() {
    const active = [...state.linked];
    return {
      status: 200,
      body: {
        activeSocialAccounts: active,
        displayNames: active.map((platform) => ({ platform, id: `${platform}-vsmallshop`, username: 'vsmallshop', displayName: 'VSmall Shop' })),
        monthlyPostCount: state.posts.length,
      },
    };
  }

  async function readJson(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const text = Buffer.concat(chunks).toString('utf8');
    return text ? JSON.parse(text) : {};
  }

  async function api(req, url) {
    const auth = req.headers.authorization || '';
    if (!auth.startsWith('Bearer ') || auth === 'Bearer bad-key') return err(401, 102, 'API Key not valid.');
    if (req.method === 'POST' && url.pathname === '/api/post') return createPost(await readJson(req));
    if (req.method === 'GET' && url.pathname.startsWith('/api/post/')) return getPost(decodeURIComponent(url.pathname.slice('/api/post/'.length)));
    if (req.method === 'DELETE' && url.pathname === '/api/post') return deletePost(await readJson(req));
    if (req.method === 'GET' && url.pathname === '/api/history') return { status: 200, body: state.posts.slice().reverse().slice(0, 100).map(view) };
    if (req.method === 'POST' && url.pathname === '/api/analytics/post') return analytics(await readJson(req));
    if (req.method === 'GET' && url.pathname === '/api/user') return user();
    return err(404, 404, 'Not found.');
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    let out;
    let delay = 0;
    try {
      if (url.pathname === '/_mock/health') out = { status: 200, body: { status: 'ok' } };
      else if (url.pathname === '/_mock/posts') out = { status: 200, body: { posts: state.posts.map((p) => ({ id: p.id, key: p.key, platform: p.platform, status: p.status, text: p.post, mediaUrls: p.mediaUrls, link: p.link, notes: p.notes })) } };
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
        state.linked = new Set(Array.isArray(a.platforms) ? a.platforms : []);
        out = { status: 200, body: { linked: [...state.linked] } };
      } else if (url.pathname === '/connect' && req.method === 'GET') {
        const platform = url.searchParams.get('platform');
        const redirect = url.searchParams.get('redirect');
        if (platform) state.linked.add(platform.toLowerCase());
        if (redirect && /^https?:\/\//.test(redirect)) {
          res.writeHead(302, { location: redirect });
          res.end();
          log(`GET /connect 302`);
          return;
        }
        out = { status: 200, body: { linked: [...state.linked] } };
      } else if (url.pathname.startsWith('/api/')) {
        state.requests.push({ method: req.method, path: url.pathname, at: new Date().toISOString() });
        if (state.requests.length > 1000) state.requests.shift();
        if (req.method === 'POST' && url.pathname === '/api/post' && state.faults[0]) {
          const f = state.faults[0];
          if (f.kind === 'auth') {
            takeFault();
            out = err(401, 102, 'API Key not valid.');
          } else if (f.kind === 'timeout') {
            takeFault();
            delay = f.ms;
          }
        }
        if (!out) out = await api(req, url);
      } else out = err(404, 404, 'Not found.');
    } catch (e) {
      out = err(400, 101, 'Malformed request.');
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

// 作为入口运行时监听端口（测试里 import 后自行 listen(0)）
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.PORT || 12118);
  const { server } = createMockServer();
  server.listen(port, '0.0.0.0', () => console.log(`ayrshare-mock listening on :${port}`));
  for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => server.close(() => process.exit(0)));
}
