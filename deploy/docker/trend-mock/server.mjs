// 热度来源本地模拟服务（平台 SPI 计划 X1，设计变更 platform-spi #606）：YouTube Data API 项目 key 到位前，热度来源接入包 trend-youtube
// 在 dev / staging 对接它。只用 Node 22 标准库，数据按查询词确定性生成，状态（请求记录、故障）在内存。接口与官方同形（字段名、错误体
// {error: {code, message, errors: [{reason, domain}]}}），只实现接入包用到的部分：
//   GET /youtube/v3/search?part=snippet&q=&type=video&regionCode=&publishedAfter=&publishedBefore=&maxResults=&key=
//   GET /youtube/v3/videos?part=statistics&id=a,b,c&key=
// 控制接口（不是官方接口）：GET /_mock/health、GET /_mock/requests（方法、路径、q，不含 key）、POST /_mock/fault {status, reason, count}
// （之后 count 次 YouTube 请求返回该错误；count 缺省为不限，{status: 0} 清除）、POST /_mock/reset。
// 鉴权：key 缺失返回 403 forbidden（同官方），值为 bad-key 返回 400 keyInvalid。日志只打印方法、路径与状态码，不打印 key。

import http from 'node:http';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';

function hash(s) {
  return createHash('sha256').update(s).digest();
}

/** 一个查询词的确定性视频列表（5–9 条，id 与播放数按词与序号生成）。 */
export function videosFor(q) {
  const h = hash(String(q).toLowerCase());
  const n = 5 + (h[0] % 5);
  return Array.from({ length: n }, (_, i) => {
    const vh = hash(`${q}|${i}`);
    return {
      id: 'yt' + vh.toString('hex').slice(0, 9),
      title: `${q} review #${i + 1}`,
      channelTitle: `Channel ${(vh[1] % 20) + 1}`,
      views: 1000 + vh.readUInt32BE(2) % 500000,
      publishedAt: new Date(Date.UTC(2026, 10, 1 + (vh[6] % 18))).toISOString(),
    };
  });
}

const index = new Map();

function error(status, reason, message) {
  return { status, body: { error: { code: status, message, errors: [{ message, domain: 'youtube.api', reason }] } } };
}

export function createMockServer(options = {}) {
  const log = options.log ?? ((line) => console.log(line));
  const state = { requests: [], fault: null };

  function youtube(url) {
    const key = url.searchParams.get('key');
    if (!key) return error(403, 'forbidden', 'The request is missing a valid API key.');
    if (key === 'bad-key') return error(400, 'keyInvalid', 'API key not valid. Please pass a valid API key.');
    if (state.fault && state.fault.status) {
      const f = state.fault;
      if (f.count !== undefined) {
        f.count -= 1;
        if (f.count <= 0) state.fault = null;
      }
      const res = error(f.status, f.reason || 'backendError', `mock fault ${f.status}`);
      if (f.status === 429) res.headers = { 'retry-after': '2' };
      return res;
    }
    if (url.pathname === '/youtube/v3/search') {
      const q = url.searchParams.get('q');
      if (!q) return error(400, 'invalidParameter', 'q is required');
      const max = Math.min(50, Number(url.searchParams.get('maxResults') || 5));
      const all = videosFor(q);
      all.forEach((v) => index.set(v.id, v));
      const items = all.slice(0, max).map((v) => ({
        kind: 'youtube#searchResult',
        id: { kind: 'youtube#video', videoId: v.id },
        snippet: { title: v.title, channelTitle: v.channelTitle, publishedAt: v.publishedAt },
      }));
      return {
        status: 200,
        body: { kind: 'youtube#searchListResponse', regionCode: url.searchParams.get('regionCode') || 'US', pageInfo: { totalResults: all.length * 37, resultsPerPage: items.length }, items },
      };
    }
    if (url.pathname === '/youtube/v3/videos') {
      const ids = (url.searchParams.get('id') || '').split(',').filter(Boolean);
      if (ids.length > 50) return error(400, 'invalidParameter', 'too many ids');
      const items = ids
        .filter((id) => index.has(id))
        .map((id) => ({ kind: 'youtube#video', id, statistics: { viewCount: String(index.get(id).views), likeCount: '0' } }));
      return { status: 200, body: { kind: 'youtube#videoListResponse', items } };
    }
    return error(404, 'notFound', 'not found');
  }

  async function readJson(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const text = Buffer.concat(chunks).toString('utf8');
    return text ? JSON.parse(text) : {};
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    let out;
    try {
      if (url.pathname === '/_mock/health') out = { status: 200, body: { status: 'ok' } };
      else if (url.pathname === '/_mock/requests') out = { status: 200, body: { requests: state.requests } };
      else if (url.pathname === '/_mock/reset' && req.method === 'POST') {
        state.requests.length = 0;
        state.fault = null;
        out = { status: 200, body: { reset: true } };
      } else if (url.pathname === '/_mock/fault' && req.method === 'POST') {
        const f = await readJson(req);
        state.fault = f.status ? { status: Number(f.status), reason: f.reason, count: f.count === undefined ? undefined : Number(f.count) } : null;
        out = { status: 200, body: { fault: state.fault } };
      } else if (url.pathname.startsWith('/youtube/v3/') && req.method === 'GET') {
        state.requests.push({ method: req.method, path: url.pathname, q: url.searchParams.get('q'), at: new Date().toISOString() });
        if (state.requests.length > 1000) state.requests.shift();
        out = youtube(url);
      } else out = error(404, 'notFound', 'not found');
    } catch (e) {
      out = error(400, 'parseError', 'bad request');
    }
    const body = JSON.stringify(out.body);
    res.writeHead(out.status, { 'content-type': 'application/json; charset=utf-8', ...(out.headers || {}) });
    res.end(body);
    log(`${req.method} ${url.pathname} ${out.status}`);
  });
  return { server, state, close: () => server.close() };
}

// 作为入口运行时监听端口（测试里 import 后自行 listen(0)）
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.PORT || 12117);
  const { server } = createMockServer();
  server.listen(port, '0.0.0.0', () => console.log(`trend-mock listening on :${port}`));
  for (const sig of ['SIGINT', 'SIGTERM']) process.on(sig, () => server.close(() => process.exit(0)));
}
