// Claude API 本地模拟服务（平台 SPI 计划 N1，设计变更 platform-spi #510）：Claude API 的 key 与月预算到位前，AI 接入包 ai-claude 在 dev / staging
// 对接它。只用 Node 22 标准库，状态在内存。接口与官方同形（字段名、错误体 {type:"error", error:{type, message}}、批量结果 JSONL），
// 只实现接入包用到的部分：
//   POST /v1/messages                         同步补全：有 output_config.format.schema 时按 schema 生成固定的合法 JSON，否则返回固定文本
//   POST /v1/messages/batches                 提交批量（requests[].custom_id / params）
//   GET  /v1/messages/batches/{id}            查询：第一次 in_progress，之后 ended（MOCK_BATCH_POLLS 可调）
//   GET  /v1/messages/batches/{id}/results    结果 JSONL（按提交的倒序返回，验证调用方按 custom_id 对应）
// 服务端工具（平台 SPI 计划 X1-1）：请求 tools 里有 web_search_*（任意版本）时，应答先给一组 server_tool_use + web_search_tool_result，
// 正文块带 web_search_result_location 引用，usage.server_tool_use.web_search_requests = 1；结构化输出时数组给 3 条、名为 url 的字段给 https 链接。
// 可预测的失败（模型名触发）：mock-refusal → stop_reason=refusal；mock-error-<状态码> → 该状态码的错误体（429 带 retry-after: 1）。
// 控制接口（不是官方接口）：GET /_mock/health、GET /_mock/requests（收到的请求摘要：方法、路径、模型、是否带 schema / 缓存标记 / 回落；不含正文与 key）、
// POST /_mock/reset。查询串（SDK 对 beta 端点带 ?beta=true）忽略。
// 鉴权：x-api-key 或 Authorization: Bearer 非空即可（任意值），缺失 401。日志只打印方法、路径与状态码，不打印请求体（提示词可能含业务数据）。

import http from 'node:http';
import { randomBytes, createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';

function id(prefix) {
  return prefix + randomBytes(12).toString('hex');
}

function tokens(text) {
  return Math.max(1, Math.ceil((text || '').length / 4));
}

function iso(ms = Date.now()) {
  return new Date(ms).toISOString();
}

class ApiError extends Error {
  constructor(status, type, message) {
    super(message);
    this.status = status;
    this.type = type;
  }
}

const ERROR_TYPES = {
  400: 'invalid_request_error',
  401: 'authentication_error',
  402: 'billing_error',
  403: 'permission_error',
  404: 'not_found_error',
  413: 'request_too_large',
  429: 'rate_limit_error',
  500: 'api_error',
  529: 'overloaded_error',
};

/** 按 JSON Schema（结构化输出子集）生成一个确定的合法值。 */
export const WEB_SEARCH_URL = 'https://news.example.com/gift-guide-2026';
const WEB_SUBJECTS = ['neck fan', 'heated vest', 'mini projector'];

export function sampleFor(schema, depth = 0, web = false, key = '', index = 0) {
  if (!schema || typeof schema !== 'object' || depth > 8) return null;
  if (Array.isArray(schema.enum) && schema.enum.length) return schema.enum[0];
  if ('const' in schema) return schema.const;
  let type = schema.type;
  if (Array.isArray(type)) type = type.find((t) => t !== 'null') || type[0];
  if (!type && schema.properties) type = 'object';
  switch (type) {
    case 'object': {
      const out = {};
      const props = schema.properties || {};
      for (const k of Object.keys(props)) out[k] = sampleFor(props[k], depth + 1, web, k, index);
      return out;
    }
    case 'array': {
      const n = web ? Math.max(3, schema.minItems || 0) : Math.max(1, schema.minItems || 0);
      return Array.from({ length: n }, (_, i) => sampleFor(schema.items || { type: 'string' }, depth + 1, web, key, i));
    }
    case 'string':
      if (web && /url$/i.test(key)) return `${WEB_SEARCH_URL}#${index + 1}`;
      if (web && key === 'subject') return WEB_SUBJECTS[index % WEB_SUBJECTS.length];
      return schema.minLength && schema.minLength > 4 ? 'm'.repeat(schema.minLength) : 'mock';
    case 'integer':
      return typeof schema.minimum === 'number' ? Math.ceil(schema.minimum) : 1;
    case 'number':
      return typeof schema.minimum === 'number' ? schema.minimum : 1;
    case 'boolean':
      return true;
    case 'null':
      return null;
    default:
      return 'mock';
  }
}

/**
 * B2B 商品文案翻译（提示词 b2b-listing-translate，T8）：请求里有 <source>JSON</source> 时按源的形状给可预测的“译文”——每段文字前加 [EN] / [ZH]，
 * 源里没有的字段给空串或空列表，列表与规格行数与源一致；这样表单、集成测试和 dev 都能走通完整流程。
 */
export const TRANSLATE_MARKER = 'translator for a B2B trade site';
const TRANSLATE_FIELDS = {
  title: 's', shortText: 's', description: 's', badge: 's', highlights: 'l', tags: 'l', useCases: 's', specs: 'r',
  customization: 's', customOptions: 'l', packaging: 'l', moq: 's', sample: 's', leadTime: 's', documents: 's',
};
export function translateAnswer(system, messages) {
  if (!system.includes(TRANSLATE_MARKER)) return null;
  const userText = messages.map((m) => (typeof m.content === 'string' ? m.content : (m.content || []).map((b) => b.text || '').join('\n'))).join('\n');
  const m = /<source>\s*([\s\S]*?)\s*<\/source>/.exec(userText);
  if (!m) return null;
  let src;
  try {
    src = JSON.parse(m[1]);
  } catch {
    return null;
  }
  const tag = /into Simplified Chinese/.test(system) ? '[ZH] ' : '[EN] ';
  const t = (v) => (typeof v === 'string' && v ? tag + v : '');
  const out = {};
  for (const [k, kind] of Object.entries(TRANSLATE_FIELDS)) {
    const v = src[k];
    if (kind === 's') out[k] = t(v);
    else if (kind === 'l') out[k] = Array.isArray(v) ? v.map(t) : [];
    else out[k] = Array.isArray(v) ? v.map((r) => ({ name: t(r.name), value: t(r.value) })) : [];
  }
  return JSON.stringify(out);
}

/**
 * B2B 站在线对话（技能 b2b-chat-reply / b2b-chat-review / b2b-chat-summary / chat-translate，b2b-#21）：按系统提示里的标记识别，输出可预测、符合各自输出字段：
 *   - B2B chat assistant for VoyageSeek：按**末条用户消息**答复。含 human|人工 → needsHuman（REQUESTED）；含 price|价格|报价 → intent=PRICING、needsHuman
 *     （handoffReason=PRICING）；末条里提到的 ref（系统提示与前面各条消息里形如 ABC-1234 的编号，即目录里的 ref）进 citedRefs；否则是普通回答，语言按中文字符判断。
 *   - B2B chat summarizer：固定结构，messageRefs 引用转写里出现的消息序号（[n]），没有序号时按消息条数。
 *   - B2B chat reviewer（b2b-#35）：六个判定全 false；<answer> 里含 MOCK-COMMITMENT 时 commitment=true（其他标签里的不算）。
 *   - B2B chat translator：译文加 [EN] / [ZH] 前缀（目标是简体中文给 [ZH]），sourceLanguage 按中文字符判断。
 * 请求带 schema 时先按 schema 生成合法值，再只覆盖 schema 里有的字段，保证输出合法。
 */
export const CHAT_REPLY_MARKER = 'B2B chat assistant for VoyageSeek';
export const CHAT_SUMMARY_MARKER = 'B2B chat summarizer';
export const CHAT_REVIEW_MARKER = 'B2B chat reviewer';
export const CHAT_TRANSLATE_MARKER = 'B2B chat translator';
// 整词编号：1–6 个大写字母开头，后接一段或多段「-字母数字」（VS-1、VS-GC-101）；前后不能紧挨字母数字或连字符
const REF = /(?<![A-Za-z0-9-])[A-Z]{1,6}(?:-[A-Z0-9]+)+(?![A-Za-z0-9-])/g;
const CJK = /[\u3400-\u9fff]/;

function contentText(m) {
  return typeof m.content === 'string' ? m.content : (m.content || []).map((b) => b.text || '').join('\n');
}

function overlay(schema, fields) {
  const base = schema ? sampleFor(schema) : {};
  const props = schema?.properties;
  for (const [k, v] of Object.entries(fields)) {
    if (!props || k in props) base[k] = v;
  }
  return base;
}

export function chatAnswer(system, messages, schema) {
  const texts = messages.map(contentText);
  const last = texts[texts.length - 1] || '';
  if (system.includes(CHAT_REPLY_MARKER)) {
    // 关键词、语言、ref 只看末条里 <buyer_message>…</buyer_message> 标签内的文字（没有标签看全文）；目录只从系统提示取
    const tagged = [...last.matchAll(/<buyer_message>([\s\S]*?)<\/buyer_message>/g)];
    const buyer = tagged.length ? tagged[tagged.length - 1][1] : last;
    const zh = CJK.test(buyer);
    const wantsHuman = /human|人工/i.test(buyer);
    const pricing = /price|价格|报价/i.test(buyer);
    const catalog = new Set(system.match(REF) || []);
    const refs = [...new Set(buyer.match(REF) || [])].filter((r) => catalog.has(r));
    const handoff = pricing ? 'PRICING' : wantsHuman ? 'REQUESTED' : 'NONE';
    const answer = pricing
      ? zh ? '价格需要由业务员根据数量和规格报价，我已为您转交人工。' : 'Pricing depends on quantity and specs, so a sales rep will follow up with a quote.'
      : wantsHuman
        ? zh ? '好的，我为您转接人工同事。' : 'Sure, I will hand this over to a teammate.'
        : refs.length
          ? zh ? `这款产品 (${refs.join(', ')}) 可以定制，请告诉我数量和目标市场。` : `Yes, ${refs.join(', ')} can be customized. Tell me the quantity and target market.`
          : zh ? '您好，请问需要哪类产品、大概多少数量？' : 'Hello, which products do you need and roughly what quantity?';
    return JSON.stringify(
      overlay(schema, {
        answer,
        language: zh ? 'zh' : 'en',
        intent: pricing ? 'PRICING' : refs.length ? 'PRODUCT' : 'GENERAL',
        needsHuman: pricing || wantsHuman,
        handoffReason: handoff,
        collected: { items: refs.join(', '), quantity: '', market: '', timing: '', customization: '' },
        citedRefs: refs,
        citedArticles: [],
      }),
    );
  }
  if (system.includes(CHAT_REVIEW_MARKER)) {
    // 取最后一个 <answer>：买家的话在前面，写了同样的标签也不算
    const answers = [...last.matchAll(/<answer>([\s\S]*?)<\/answer>/g)];
    const commitment = answers.length > 0 && answers[answers.length - 1][1].includes('MOCK-COMMITMENT');
    return JSON.stringify(
      overlay(schema, {
        commitment,
        unsupportedClaim: false,
        sourcing: false,
        claimedAction: false,
        wrongLanguage: false,
        contact: false,
        reason: commitment ? 'MOCK-COMMITMENT' : '',
      }),
    );
  }
  if (system.includes(CHAT_SUMMARY_MARKER)) {
    const nums = [...new Set([...texts.join('\n').matchAll(/^\s*\[(\d+)\]/gm)].map((m) => Number(m[1])))];
    const refs = (nums.length ? nums : texts.map((_, i) => i + 1)).slice(0, 5);
    return JSON.stringify(
      overlay(schema, {
        companyRole: 'importer',
        items: 'enamel pins',
        quantity: '500 pcs',
        market: 'US',
        useCase: 'retail',
        customization: 'custom logo',
        timing: 'Q1',
        budget: '',
        concerns: ['lead time'],
        unresolved: ['final price'],
        nextStep: 'Send a quote',
        aiAnswered: ['MOQ'],
        messageRefs: refs,
      }),
    );
  }
  if (system.includes(CHAT_TRANSLATE_MARKER)) {
    const src = (/<source>\s*([\s\S]*?)\s*<\/source>/.exec(last) || [null, last])[1];
    const toZh = /into (Simplified )?Chinese/i.test(system);
    return JSON.stringify(
      overlay(schema, { translation: (toZh ? '[ZH] ' : '[EN] ') + src, sourceLanguage: CJK.test(src) ? 'zh' : 'en' }),
    );
  }
  return null;
}

function systemText(system) {
  if (!system) return '';
  if (typeof system === 'string') return system;
  return system.map((b) => b.text || '').join('\n');
}

function cacheMarked(params) {
  return Array.isArray(params.system) && params.system.some((b) => b.cache_control);
}

export function createMockServer(options = {}) {
  const cfg = {
    batchPolls: Number(options.batchPolls ?? process.env.MOCK_BATCH_POLLS ?? 1),
    log: options.log ?? ((line) => console.log(line)),
  };
  const state = { requests: [], batches: new Map(), cache: new Set() };

  function complete(params) {
    if (!params || typeof params.model !== 'string' || !params.model) {
      throw new ApiError(400, 'invalid_request_error', 'model: Field required');
    }
    if (!Array.isArray(params.messages) || params.messages.length === 0) {
      throw new ApiError(400, 'invalid_request_error', 'messages: Field required');
    }
    if (typeof params.max_tokens !== 'number' || params.max_tokens < 1) {
      throw new ApiError(400, 'invalid_request_error', 'max_tokens: Field required');
    }
    if ('temperature' in params || ('thinking' in params && params.thinking?.type === 'disabled')) {
      throw new ApiError(400, 'invalid_request_error', 'unsupported sampling or thinking parameter for this model');
    }
    const errMatch = /^mock-error-(\d{3})$/.exec(params.model);
    if (errMatch) {
      const status = Number(errMatch[1]);
      throw new ApiError(status, ERROR_TYPES[status] || 'api_error', `mock error ${status}`);
    }
    const sys = systemText(params.system);
    const promptText = sys + JSON.stringify(params.messages);
    let cacheRead = 0;
    let cacheWrite = 0;
    if (cacheMarked(params)) {
      const key = createHash('sha256').update(params.model + '\n' + sys).digest('hex');
      if (state.cache.has(key)) cacheRead = tokens(sys);
      else {
        state.cache.add(key);
        cacheWrite = tokens(sys);
      }
    }
    const refusal = params.model === 'mock-refusal';
    const schema = params.output_config?.format?.schema;
    const web = Array.isArray(params.tools) && params.tools.some((t) => typeof t?.type === 'string' && t.type.startsWith('web_search'));
    const translated = refusal ? null : (chatAnswer(sys, params.messages, schema) ?? translateAnswer(sys, params.messages));
    const text = refusal
      ? ''
      : translated !== null
        ? translated
        : schema
        ? JSON.stringify(sampleFor(schema, 0, web))
        : 'This is a mock response from claude-mock.';
    const textBlock = web
      ? {
          type: 'text',
          text,
          citations: [
            {
              type: 'web_search_result_location',
              url: WEB_SEARCH_URL,
              title: 'Gift guide 2026',
              cited_text: 'Neck fans top the list this year.',
              encrypted_index: 'bW9jaw==',
            },
          ],
        }
      : { type: 'text', text };
    const toolBlocks = web
      ? [
          { type: 'server_tool_use', id: 'srvtoolu_mock', name: 'web_search', input: { query: 'gift guide 2026' } },
          {
            type: 'web_search_tool_result',
            tool_use_id: 'srvtoolu_mock',
            content: [
              { type: 'web_search_result', url: WEB_SEARCH_URL, title: 'Gift guide 2026', encrypted_content: 'bW9jaw==', page_age: null },
            ],
          },
        ]
      : [];
    return {
      id: id('msg_mock'),
      type: 'message',
      role: 'assistant',
      model: params.model,
      content: refusal ? [] : [...toolBlocks, textBlock],
      stop_reason: refusal ? 'refusal' : 'end_turn',
      stop_sequence: null,
      ...(refusal ? { stop_details: { type: 'refusal', category: null, explanation: 'mock refusal' } } : {}),
      usage: {
        input_tokens: Math.max(1, tokens(promptText) - cacheRead - cacheWrite),
        output_tokens: tokens(text),
        cache_creation_input_tokens: cacheWrite,
        cache_read_input_tokens: cacheRead,
        ...(web ? { server_tool_use: { web_search_requests: 1, web_fetch_requests: 0 } } : {}),
      },
    };
  }

  function batchView(b, base) {
    const ended = b.polls > cfg.batchPolls;
    const n = b.requests.length;
    return {
      id: b.id,
      type: 'message_batch',
      processing_status: ended ? 'ended' : 'in_progress',
      request_counts: {
        processing: ended ? 0 : n,
        succeeded: ended ? b.results.filter((r) => r.result.type === 'succeeded').length : 0,
        errored: ended ? b.results.filter((r) => r.result.type === 'errored').length : 0,
        canceled: 0,
        expired: 0,
      },
      created_at: iso(b.createdAt),
      expires_at: iso(b.createdAt + 24 * 3600 * 1000),
      ended_at: ended ? iso() : null,
      cancel_initiated_at: null,
      archived_at: null,
      results_url: ended ? `${base}/v1/messages/batches/${b.id}/results` : null,
    };
  }

  function record(req, path, params) {
    state.requests.push({
      method: req.method,
      path,
      model: params?.model ?? null,
      structured: Boolean(params?.output_config?.format),
      webSearch: Array.isArray(params?.tools) && params.tools.some((t) => String(t?.type || '').startsWith('web_search')),
      cacheControl: params ? cacheMarked(params) : false,
      fallbacks: params?.fallbacks ?? null,
      beta: req.headers['anthropic-beta'] ?? null,
      at: iso(),
    });
    if (state.requests.length > 500) state.requests.shift();
  }

  async function readJson(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const raw = Buffer.concat(chunks).toString('utf8');
    if (!raw) return {};
    try {
      return JSON.parse(raw);
    } catch {
      throw new ApiError(400, 'invalid_request_error', 'invalid JSON body');
    }
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const base = `http://${req.headers.host || 'localhost'}`;
    let status = 200;
    let body;
    let contentType = 'application/json';
    const headers = { 'request-id': id('req_mock') };
    try {
      if (url.pathname === '/_mock/health') {
        body = { ok: true };
      } else if (url.pathname === '/_mock/requests' && req.method === 'GET') {
        body = { requests: state.requests };
      } else if (url.pathname === '/_mock/reset' && req.method === 'POST') {
        state.requests.length = 0;
        state.batches.clear();
        state.cache.clear();
        body = { ok: true };
      } else {
        const auth = req.headers['x-api-key'] || (req.headers.authorization || '').replace(/^Bearer\s+/i, '');
        if (!auth) throw new ApiError(401, 'authentication_error', 'x-api-key header is required');
        if (req.method === 'POST' && url.pathname === '/v1/messages') {
          const params = await readJson(req);
          record(req, url.pathname, params);
          body = complete(params);
        } else if (req.method === 'POST' && url.pathname === '/v1/messages/batches') {
          const payload = await readJson(req);
          record(req, url.pathname, null);
          if (!Array.isArray(payload.requests) || payload.requests.length === 0) {
            throw new ApiError(400, 'invalid_request_error', 'requests: Field required');
          }
          const seen = new Set();
          for (const r of payload.requests) {
            if (typeof r.custom_id !== 'string' || !/^[a-zA-Z0-9_-]{1,64}$/.test(r.custom_id) || seen.has(r.custom_id)) {
              throw new ApiError(400, 'invalid_request_error', 'custom_id must be unique and match ^[a-zA-Z0-9_-]{1,64}$');
            }
            seen.add(r.custom_id);
          }
          const b = { id: id('msgbatch_mock'), requests: payload.requests, polls: 0, createdAt: Date.now(), results: [] };
          b.results = payload.requests.map((r) => {
            try {
              return { custom_id: r.custom_id, result: { type: 'succeeded', message: complete(r.params) } };
            } catch (e) {
              const err = e instanceof ApiError ? e : new ApiError(500, 'api_error', 'mock failure');
              return { custom_id: r.custom_id, result: { type: 'errored', error: { type: 'error', error: { type: err.type, message: err.message } } } };
            }
          });
          state.batches.set(b.id, b);
          body = batchView(b, base);
        } else {
          const m = /^\/v1\/messages\/batches\/([^/]+)(\/results)?$/.exec(url.pathname);
          const b = m && state.batches.get(m[1]);
          if (req.method === 'GET' && b && !m[2]) {
            record(req, '/v1/messages/batches/{id}', null);
            b.polls += 1;
            body = batchView(b, base);
          } else if (req.method === 'GET' && b && m[2]) {
            record(req, '/v1/messages/batches/{id}/results', null);
            if (b.polls <= cfg.batchPolls) throw new ApiError(400, 'invalid_request_error', 'batch has not ended');
            contentType = 'application/binary';
            body = [...b.results].reverse().map((r) => JSON.stringify(r)).join('\n') + '\n';
          } else {
            throw new ApiError(404, 'not_found_error', 'Not found');
          }
        }
      }
    } catch (e) {
      const err = e instanceof ApiError ? e : new ApiError(500, 'api_error', 'mock internal error');
      status = err.status;
      body = { type: 'error', error: { type: err.type, message: err.message }, request_id: headers['request-id'] };
      if (status === 429) headers['retry-after'] = '1';
    }
    const out = typeof body === 'string' ? body : JSON.stringify(body);
    res.writeHead(status, { 'content-type': contentType, ...headers });
    res.end(out);
    if (url.pathname !== '/_mock/health') cfg.log(`${req.method} ${url.pathname} ${status}`);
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
  const port = Number(process.env.PORT || 12114);
  const { server, config, close } = createMockServer();
  server.listen(port, '0.0.0.0', () => {
    console.log(`claude-mock listening on :${port} batch_polls=${config.batchPolls}`);
  });
  for (const sig of ['SIGTERM', 'SIGINT']) {
    process.on(sig, () => {
      close().then(() => process.exit(0));
      setTimeout(() => process.exit(0), 2000).unref();
    });
  }
}
