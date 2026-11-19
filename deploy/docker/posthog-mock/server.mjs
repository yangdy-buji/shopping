// PostHog 本地模拟服务（平台 SPI 计划 K2）：PostHog 项目到位前，分析接入包 analytics-posthog（服务端发件箱转发）与买家站浏览事件在 dev / staging
// 对接它。只用 Node 22 标准库，状态在内存（上限 20000 条，超出丢最早的）。只实现用到的部分，线格式与 PostHog 同形：
//   POST /batch/、/capture/、/e/、/i/v0/e/   采集：{api_key, batch:[{event, distinct_id, timestamp, uuid, properties}]} 或单条 {api_key, event, ...}；
//                                            任意 Content-Type 都按 JSON 解析（买家站用 text/plain 免预检）；uuid 去重；api_key 不对 401；body 非法 400
//   POST /api/projects/{id}/query/          漏斗查询（FunnelsQuery）：Authorization: Bearer <个人 key>，按 series 顺序返回每步人数——先用 $identify 把
//                                            $anon_distinct_id 并到 distinct_id，每个人按时间顺序依次匹配各步；dateRange 按 UTC 日、含两端
// 控制接口（不是官方接口）：GET /_received[?event=名]、DELETE /_received、GET|POST /_mock/fault（{status, count}：之后 count 次采集返回该状态，
// 429 带 Retry-After: 2；count 0 清除）、GET /healthz。CORS：Access-Control-Allow-Origin: *，OPTIONS 204。
// 日志只打印方法、路径、状态码与条数，不打印 api_key 与事件属性值。

import http from 'node:http';
import { pathToFileURL } from 'node:url';

const CAPTURE_PATHS = new Set(['/batch', '/capture', '/e', '/i/v0/e']);
const MAX_EVENTS = 20000;

function normalizePath(p) {
  return p.length > 1 && p.endsWith('/') ? p.slice(0, -1) : p;
}

/** 有序漏斗：events 为已收到的全部事件；series 为事件名列表；from / to 为 YYYY-MM-DD（UTC，含两端）。返回每步人数。 */
export function computeFunnel(events, series, from, to) {
  const parent = new Map();
  const find = (x) => {
    if (!parent.has(x)) parent.set(x, x);
    let r = x;
    while (parent.get(r) !== r) r = parent.get(r);
    let c = x;
    while (parent.get(c) !== r) {
      const n = parent.get(c);
      parent.set(c, r);
      c = n;
    }
    return r;
  };
  for (const e of events) {
    if (e.event === '$identify' && e.properties && typeof e.properties.$anon_distinct_id === 'string') {
      const a = find(e.properties.$anon_distinct_id);
      const b = find(e.distinct_id);
      if (a !== b) parent.set(a, b);
    }
  }
  const start = from ? Date.parse(from + 'T00:00:00.000Z') : -Infinity;
  const end = to ? Date.parse(to + 'T00:00:00.000Z') + 86400000 : Infinity;
  const wanted = new Set(series);
  const byPerson = new Map();
  for (const e of events) {
    if (!wanted.has(e.event)) continue;
    const t = Date.parse(e.timestamp);
    if (!(t >= start && t < end)) continue;
    const p = find(e.distinct_id);
    if (!byPerson.has(p)) byPerson.set(p, []);
    byPerson.get(p).push({ event: e.event, t });
  }
  const counts = series.map(() => 0);
  for (const list of byPerson.values()) {
    list.sort((a, b) => a.t - b.t);
    let step = 0;
    for (const ev of list) {
      if (step < series.length && ev.event === series[step]) step++;
    }
    for (let i = 0; i < step; i++) counts[i]++;
  }
  return series.map((name, i) => ({ action_id: name, name, order: i, count: counts[i] }));
}

export function createMockServer(options = {}) {
  const cfg = {
    projectKey: options.projectKey ?? process.env.POSTHOG_MOCK_PROJECT_KEY ?? 'phc_mock_project_key',
    personalKey: options.personalKey ?? process.env.POSTHOG_MOCK_PERSONAL_KEY ?? 'phx_mock_personal_key',
  };
  const log = options.log ?? ((m) => console.log(m));
  const state = { events: [], uuids: new Set(), fault: { status: 0, count: 0 } };

  function cors(res) {
    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Access-Control-Allow-Methods', 'GET, POST, DELETE, OPTIONS');
    res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Authorization');
    res.setHeader('Access-Control-Max-Age', '600');
  }

  function send(res, status, body, extra = {}) {
    res.writeHead(status, { 'content-type': 'application/json', ...extra });
    res.end(JSON.stringify(body));
  }

  function readBody(req) {
    return new Promise((resolve, reject) => {
      const chunks = [];
      let size = 0;
      req.on('data', (c) => {
        size += c.length;
        if (size > 20 * 1024 * 1024) {
          reject(new Error('too large'));
          req.destroy();
          return;
        }
        chunks.push(c);
      });
      req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
      req.on('error', reject);
    });
  }

  function parseJson(text) {
    try {
      return JSON.parse(text);
    } catch {
      return undefined;
    }
  }

  function store(raw, lib) {
    if (!raw || typeof raw !== 'object' || typeof raw.event !== 'string' || !raw.event) return false;
    const distinct = raw.distinct_id ?? raw.properties?.distinct_id;
    if (typeof distinct !== 'string' && typeof distinct !== 'number') return false;
    const uuid = typeof raw.uuid === 'string' && raw.uuid ? raw.uuid : null;
    if (uuid && state.uuids.has(uuid)) return true;
    const properties = raw.properties && typeof raw.properties === 'object' ? { ...raw.properties } : {};
    delete properties.token;
    const e = {
      event: raw.event,
      distinct_id: String(distinct),
      timestamp: typeof raw.timestamp === 'string' && !Number.isNaN(Date.parse(raw.timestamp)) ? raw.timestamp : new Date().toISOString(),
      uuid,
      properties,
      lib: properties.$lib ?? lib ?? null,
      receivedAt: new Date().toISOString(),
    };
    state.events.push(e);
    if (uuid) state.uuids.add(uuid);
    while (state.events.length > MAX_EVENTS) {
      const old = state.events.shift();
      if (old.uuid) state.uuids.delete(old.uuid);
    }
    return true;
  }

  async function capture(req, res) {
    if (state.fault.count > 0) {
      state.fault.count--;
      const status = state.fault.status;
      return send(res, status, { type: 'mock_fault', code: 'fault', detail: 'injected fault' }, status === 429 ? { 'retry-after': '2' } : {});
    }
    const body = parseJson(await readBody(req));
    if (!body || typeof body !== 'object') return send(res, 400, { type: 'validation_error', code: 'invalid_payload', detail: 'body is not JSON' });
    const key = body.api_key ?? body.token ?? body.properties?.token;
    if (key !== cfg.projectKey) return send(res, 401, { type: 'authentication_error', code: 'invalid_api_key', detail: 'Project API key invalid' });
    const list = Array.isArray(body.batch) ? body.batch : Array.isArray(body) ? body : [body];
    if (!list.length) return send(res, 400, { type: 'validation_error', code: 'empty_batch', detail: 'no events' });
    for (const e of list) {
      if (!e || typeof e.event !== 'string' || (e.distinct_id == null && e.properties?.distinct_id == null)) {
        return send(res, 400, { type: 'validation_error', code: 'invalid_event', detail: 'event and distinct_id are required' });
      }
    }
    let accepted = 0;
    for (const e of list) if (store(e, null)) accepted++;
    res.mockCount = accepted;
    return send(res, 200, { status: 1 });
  }

  async function query(req, res) {
    const auth = req.headers.authorization || '';
    if (auth !== `Bearer ${cfg.personalKey}`) {
      return send(res, 401, { type: 'authentication_error', code: 'not_authenticated', detail: 'Personal API key invalid' });
    }
    const body = parseJson(await readBody(req));
    const q = body?.query;
    if (!q || q.kind !== 'FunnelsQuery' || !Array.isArray(q.series) || q.series.length < 2) {
      return send(res, 400, { type: 'validation_error', code: 'invalid_input', detail: 'FunnelsQuery with at least 2 series is required' });
    }
    const series = q.series.map((s) => s?.event).filter((s) => typeof s === 'string');
    if (series.length !== q.series.length) return send(res, 400, { type: 'validation_error', code: 'invalid_input', detail: 'series must be EventsNode' });
    const results = computeFunnel(state.events, series, q.dateRange?.date_from, q.dateRange?.date_to);
    return send(res, 200, { results, is_cached: false, timezone: 'UTC' });
  }

  async function fault(req, res) {
    if (req.method === 'POST') {
      const body = parseJson(await readBody(req)) || {};
      const count = Number(body.count) || 0;
      const status = Number(body.status) || 503;
      state.fault = count > 0 ? { status, count } : { status: 0, count: 0 };
    }
    return send(res, 200, state.fault);
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const path = normalizePath(url.pathname);
    cors(res);
    try {
      if (req.method === 'OPTIONS') {
        res.writeHead(204);
        res.end();
      } else if (CAPTURE_PATHS.has(path) && req.method === 'POST') {
        await capture(req, res);
      } else if (/^\/api\/projects\/[^/]+\/query$/.test(path) && req.method === 'POST') {
        await query(req, res);
      } else if (path === '/_received' && req.method === 'GET') {
        const name = url.searchParams.get('event');
        const events = name ? state.events.filter((e) => e.event === name) : state.events;
        send(res, 200, { count: events.length, events });
      } else if (path === '/_received' && req.method === 'DELETE') {
        state.events = [];
        state.uuids.clear();
        send(res, 200, { count: 0 });
      } else if (path === '/_mock/fault' && (req.method === 'GET' || req.method === 'POST')) {
        await fault(req, res);
      } else if (path === '/healthz' && req.method === 'GET') {
        send(res, 200, { status: 'ok' });
      } else {
        send(res, 404, { type: 'not_found', detail: 'not found' });
      }
    } catch (e) {
      send(res, 400, { type: 'validation_error', detail: 'bad request' });
    }
    log(`${req.method} ${path} ${res.statusCode}${res.mockCount != null ? ` events=${res.mockCount}` : ''}`);
  });

  const close = () =>
    new Promise((resolve) => {
      server.close(() => resolve());
      server.closeAllConnections?.();
    });

  return { server, state, config: cfg, close };
}

// 作为入口运行时监听端口（测试里 import 后自行 listen(0)）
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.PORT || 12115);
  const { server, close } = createMockServer();
  server.listen(port, '0.0.0.0', () => {
    console.log(`posthog-mock listening on :${port}`);
  });
  for (const sig of ['SIGTERM', 'SIGINT']) {
    process.on(sig, () => {
      close().then(() => process.exit(0));
      setTimeout(() => process.exit(0), 2000).unref();
    });
  }
}
