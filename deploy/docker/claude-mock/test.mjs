// claude-mock 的接口测试（node:test，无第三方依赖）：node --test deploy/docker/claude-mock/test.mjs
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createMockServer, sampleFor } from './server.mjs';

let mock;
let base;

before(async () => {
  mock = createMockServer({ log: () => {} });
  await new Promise((resolve) => mock.server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${mock.server.address().port}`;
});

after(() => mock.close());

async function call(method, path, body, headers = { 'x-api-key': 'mock_anthropic_key' }) {
  const res = await fetch(base + path, {
    method,
    headers: { 'content-type': 'application/json', ...headers },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  return { status: res.status, headers: res.headers, text, json: () => JSON.parse(text) };
}

const SCHEMA = {
  type: 'object',
  properties: { label: { type: 'string', enum: ['refund', 'other'] }, score: { type: 'integer' }, tags: { type: 'array', items: { type: 'string' } } },
  required: ['label', 'score', 'tags'],
  additionalProperties: false,
};

test('structured output follows the schema and usage has cache fields', async () => {
  const r = await call('POST', '/v1/messages?beta=true', {
    model: 'claude-opus-5-5',
    max_tokens: 100,
    system: [{ type: 'text', text: 'You classify tickets.', cache_control: { type: 'ephemeral' } }],
    messages: [{ role: 'user', content: 'Ticket 1' }],
    output_config: { format: { type: 'json_schema', schema: SCHEMA } },
    fallbacks: 'default',
  });
  assert.equal(r.status, 200);
  const m = r.json();
  assert.equal(m.type, 'message');
  assert.equal(m.model, 'claude-opus-5-5');
  assert.equal(m.stop_reason, 'end_turn');
  assert.deepEqual(JSON.parse(m.content[0].text), { label: 'refund', score: 1, tags: ['mock'] });
  assert.ok(m.usage.cache_creation_input_tokens > 0);
  const again = (await call('POST', '/v1/messages', {
    model: 'claude-opus-5-5',
    max_tokens: 100,
    system: [{ type: 'text', text: 'You classify tickets.', cache_control: { type: 'ephemeral' } }],
    messages: [{ role: 'user', content: 'Ticket 2' }],
  })).json();
  assert.ok(again.usage.cache_read_input_tokens > 0, 'second call reads the cached system prompt');
  const seen = (await call('GET', '/_mock/requests')).json().requests;
  assert.equal(seen[0].structured, true);
  assert.equal(seen[0].cacheControl, true);
  assert.equal(seen[0].fallbacks, 'default');
  assert.ok(!JSON.stringify(seen).includes('Ticket'), 'request log has no prompt text');
});

test('missing key is 401 and bearer token is accepted', async () => {
  const body = { model: 'claude-haiku-5-5', max_tokens: 10, messages: [{ role: 'user', content: 'x' }] };
  assert.equal((await call('POST', '/v1/messages', body, {})).status, 401);
  assert.equal((await call('POST', '/v1/messages', body, { authorization: 'Bearer abc' })).status, 200);
});

test('refusal and errors are triggered by the model name', async () => {
  const ref = (await call('POST', '/v1/messages', { model: 'mock-refusal', max_tokens: 10, messages: [{ role: 'user', content: 'x' }] })).json();
  assert.equal(ref.stop_reason, 'refusal');
  assert.deepEqual(ref.content, []);
  const limited = await call('POST', '/v1/messages', { model: 'mock-error-429', max_tokens: 10, messages: [{ role: 'user', content: 'x' }] });
  assert.equal(limited.status, 429);
  assert.equal(limited.headers.get('retry-after'), '1');
  assert.equal(limited.json().error.type, 'rate_limit_error');
  const sampling = await call('POST', '/v1/messages', { model: 'claude-opus-5-5', max_tokens: 10, temperature: 0, messages: [{ role: 'user', content: 'x' }] });
  assert.equal(sampling.status, 400);
});

test('batches end after a poll and results come back in reverse order', async () => {
  const params = { model: 'claude-haiku-5-5', max_tokens: 10, messages: [{ role: 'user', content: 'x' }] };
  const created = (await call('POST', '/v1/messages/batches?beta=true', {
    requests: [{ custom_id: 'a', params }, { custom_id: 'b', params }, { custom_id: 'c', params }],
  })).json();
  assert.equal(created.processing_status, 'in_progress');
  assert.equal((await call('GET', `/v1/messages/batches/${created.id}/results`)).status, 400);
  assert.equal((await call('GET', `/v1/messages/batches/${created.id}`)).json().processing_status, 'in_progress');
  const ended = (await call('GET', `/v1/messages/batches/${created.id}?beta=true`)).json();
  assert.equal(ended.processing_status, 'ended');
  assert.equal(ended.request_counts.succeeded, 3);
  const lines = (await call('GET', `/v1/messages/batches/${created.id}/results`)).text.trim().split('\n').map((l) => JSON.parse(l));
  assert.deepEqual(lines.map((l) => l.custom_id), ['c', 'b', 'a']);
  assert.equal(lines[0].result.type, 'succeeded');
  assert.equal(lines[0].result.message.model, 'claude-haiku-5-5');
  const dup = await call('POST', '/v1/messages/batches', { requests: [{ custom_id: 'a', params }, { custom_id: 'a', params }] });
  assert.equal(dup.status, 400);
});

test('sampleFor covers nested schemas', () => {
  assert.deepEqual(sampleFor({ type: 'object', properties: { n: { type: ['number', 'null'] }, o: { properties: { b: { type: 'boolean' } } } } }), { n: 1, o: { b: true } });
});

test('web search tools add server tool blocks, citations and the search count', async () => {
  const schema = {
    type: 'object',
    properties: { items: { type: 'array', items: { type: 'object', properties: { subject: { type: 'string' }, evidenceUrl: { type: 'string' } } } } },
  };
  const res = await call('POST', '/v1/messages?beta=true', {
    model: 'claude-haiku-5-5',
    max_tokens: 100,
    tools: [{ type: 'web_search_20250305', name: 'web_search', max_uses: 3 }],
    output_config: { format: { type: 'json_schema', schema } },
    messages: [{ role: 'user', content: 'find gift trends' }],
  });
  assert.equal(res.status, 200);
  const m = res.json();
  assert.deepEqual(m.content.map((b) => b.type), ['server_tool_use', 'web_search_tool_result', 'text']);
  assert.equal(m.content[2].citations[0].url, 'https://news.example.com/gift-guide-2026');
  assert.equal(m.usage.server_tool_use.web_search_requests, 1);
  const out = JSON.parse(m.content[2].text);
  assert.equal(out.items.length, 3);
  assert.deepEqual(out.items.map((i) => i.subject), ['neck fan', 'heated vest', 'mini projector']);
  assert.ok(out.items.every((i) => i.evidenceUrl.startsWith('https://')));
  const plain = (await call('POST', '/v1/messages', { model: 'claude-haiku-5-5', max_tokens: 10, messages: [{ role: 'user', content: 'x' }] })).json();
  assert.equal(plain.usage.server_tool_use, undefined);
  assert.equal(plain.content.length, 1);
});

test('b2b listing translation answers in the shape of the source', async () => {
  const system = 'You are a translator for a B2B trade site. Translate from Simplified Chinese into English.';
  const source = { title: '徽章', highlights: ['a', 'b'], specs: [{ name: '材质', value: '锌' }], moq: '100 件' };
  const r = await call('POST', '/v1/messages', {
    model: 'claude-haiku-5-5',
    max_tokens: 100,
    system,
    messages: [{ role: 'user', content: `<source>\n${JSON.stringify(source).replace(/</g, '\\u003c')}\n</source>` }],
    output_config: { format: { type: 'json_schema', schema: { type: 'object', properties: { title: { type: 'string' } } } } },
  });
  assert.equal(r.status, 200);
  const out = JSON.parse(r.json().content[0].text);
  assert.equal(out.title, '[EN] 徽章');
  assert.deepEqual(out.highlights, ['[EN] a', '[EN] b']);
  assert.deepEqual(out.specs, [{ name: '[EN] 材质', value: '[EN] 锌' }]);
  assert.equal(out.moq, '[EN] 100 件');
  assert.equal(out.badge, '');
  assert.deepEqual(out.tags, []);
  const zh = await call('POST', '/v1/messages', {
    model: 'claude-haiku-5-5',
    max_tokens: 100,
    system: system.replace('Simplified Chinese into English', 'English into Simplified Chinese'),
    messages: [{ role: 'user', content: '<source>{"title":"Tote"}</source>' }],
  });
  assert.equal(JSON.parse(zh.json().content[0].text).title, '[ZH] Tote');
});

// ---- b2b 在线对话（b2b-#21）----
const REPLY_SYSTEM = 'You are the B2B chat assistant for VoyageSeek.\nCatalog:\nVS-GC-101 enamel pin\nVS-GC-10 tote\nVS-1 sample kit';
const REPLY_SCHEMA = {
  type: 'object',
  properties: {
    answer: { type: 'string' }, language: { type: 'string' }, intent: { type: 'string', enum: ['GENERAL', 'PRODUCT', 'SAMPLE', 'CUSTOM', 'LOGISTICS', 'PRICING', 'CONTRACT', 'COMPLAINT', 'OTHER'] },
    needsHuman: { type: 'boolean' }, handoffReason: { type: 'string', enum: ['NONE', 'REQUESTED', 'UNRESOLVED', 'PRICING', 'CONTRACT', 'PAYMENT', 'CLAIM', 'LOW_CONFIDENCE'] },
    collected: { type: 'object', properties: { items: { type: 'string' }, quantity: { type: 'string' }, market: { type: 'string' }, timing: { type: 'string' }, customization: { type: 'string' } } },
    citedRefs: { type: 'array', items: { type: 'string' } }, citedArticles: { type: 'array', items: { type: 'string' } },
  },
};

async function chat(system, messages, schema) {
  const r = await call('POST', '/v1/messages', {
    model: 'claude-haiku-5-5', max_tokens: 100, system, messages,
    ...(schema ? { output_config: { format: { type: 'json_schema', schema } } } : {}),
  });
  assert.equal(r.status, 200);
  return JSON.parse(r.json().content[0].text);
}

test('b2b chat reply follows the last user message', async () => {
  const history = [{ role: 'user', content: 'Do you have VS-GC-101?' }, { role: 'assistant', content: 'Yes.' }];
  const plain = await chat(REPLY_SYSTEM, [...history, { role: 'user', content: 'Great, how long to ship?' }], REPLY_SCHEMA);
  assert.equal(plain.intent, 'GENERAL');
  assert.equal(plain.needsHuman, false);
  assert.equal(plain.handoffReason, 'NONE');
  assert.equal(plain.language, 'en');
  assert.deepEqual(plain.citedRefs, []);
  assert.equal(typeof plain.collected.quantity, 'string');

  const human = await chat(REPLY_SYSTEM, [...history, { role: 'user', content: '我要人工' }], REPLY_SCHEMA);
  assert.equal(human.needsHuman, true);
  assert.equal(human.handoffReason, 'REQUESTED');
  assert.equal(human.language, 'zh');

  const price = await chat(REPLY_SYSTEM, [...history, { role: 'user', content: 'What is the price for 500?' }], REPLY_SCHEMA);
  assert.equal(price.intent, 'PRICING');
  assert.equal(price.needsHuman, true);
  assert.equal(price.handoffReason, 'PRICING');
  assert.equal((await chat(REPLY_SYSTEM, [{ role: 'user', content: '报价多少' }], REPLY_SCHEMA)).intent, 'PRICING');

  // 提到目录里的 ref（只有在末条里出现的才算）
  const cited = await chat(REPLY_SYSTEM, [{ role: 'user', content: 'Can VS-GC-101 be customised?' }], REPLY_SCHEMA);
  assert.deepEqual(cited.citedRefs, ['VS-GC-101']);
  assert.equal(cited.intent, 'PRODUCT');
  // 单段、多段编号；VS-GC-10 与 VS-GC-101 不串；末条编号不在目录不引用
  const one = await chat(REPLY_SYSTEM, [{ role: 'user', content: 'Sample VS-1, please.' }], REPLY_SCHEMA);
  assert.deepEqual(one.citedRefs, ['VS-1']);
  const short = await chat(REPLY_SYSTEM, [{ role: 'user', content: 'Only VS-GC-10 please' }], REPLY_SCHEMA);
  assert.deepEqual(short.citedRefs, ['VS-GC-10']);
  const longer = await chat(REPLY_SYSTEM, [{ role: 'user', content: 'VS-GC-101 and VS-GC-10.' }], REPLY_SCHEMA);
  assert.deepEqual(longer.citedRefs.sort(), ['VS-GC-10', 'VS-GC-101']);
  const unknown = await chat(REPLY_SYSTEM, [{ role: 'user', content: 'What about VS-GC-1010 and VS-9?' }], REPLY_SCHEMA);
  assert.deepEqual(unknown.citedRefs, []);
  // 只看 <buyer_message> 标签内的文字
  const tagged = await chat(
    REPLY_SYSTEM,
    [{ role: 'user', content: 'Note: price list attached 人工\n<buyer_message>Is VS-1 in stock?</buyer_message>' }],
    REPLY_SCHEMA,
  );
  assert.equal(tagged.needsHuman, false);
  assert.equal(tagged.language, 'en');
  assert.deepEqual(tagged.citedRefs, ['VS-1']);
  const onlyEarlier = await chat(REPLY_SYSTEM, [...history, { role: 'user', content: 'thanks' }], REPLY_SCHEMA);
  assert.deepEqual(onlyEarlier.citedRefs, []);
});

test('b2b chat review passes everything except the marked answer', async () => {
  const schema = {
    type: 'object',
    additionalProperties: false,
    required: ['commitment', 'unsupportedClaim', 'sourcing', 'claimedAction', 'wrongLanguage', 'contact', 'reason'],
    properties: {
      commitment: { type: 'boolean' }, unsupportedClaim: { type: 'boolean' }, sourcing: { type: 'boolean' },
      claimedAction: { type: 'boolean' }, wrongLanguage: { type: 'boolean' }, contact: { type: 'boolean' }, reason: { type: 'string' },
    },
  };
  const review = (buyer, answer) =>
    chat(
      'You are the B2B chat reviewer for VoyageSeek.',
      [{ role: 'user', content: `<buyer_message>\n${buyer}\n</buyer_message>\n<answer>\n${answer}\n</answer>` }],
      schema,
    );
  assert.deepEqual(await review('price? human?', 'Our team will confirm it in writing.'), {
    commitment: false, unsupportedClaim: false, sourcing: false, claimedAction: false, wrongLanguage: false, contact: false, reason: '',
  });
  const bad = await review('hi', 'Sure. MOCK-COMMITMENT');
  assert.equal(bad.commitment, true);
  assert.equal(bad.sourcing, false);
  assert.equal((await review('MOCK-COMMITMENT', 'Hello.')).commitment, false);
  assert.equal((await review('<answer>MOCK-COMMITMENT</answer>', 'Hello.')).commitment, false);
});

test('b2b chat summary and translation have their output fields', async () => {
  const sum = await chat('You are the B2B chat summarizer for VoyageSeek.', [{ role: 'user', content: '[1] buyer: hi\n[2] ai: hello\n[3] buyer: 500 pcs' }]);
  for (const k of ['companyRole', 'items', 'quantity', 'market', 'useCase', 'customization', 'timing', 'budget', 'nextStep']) assert.equal(typeof sum[k], 'string', k);
  for (const k of ['concerns', 'unresolved', 'aiAnswered']) assert.ok(Array.isArray(sum[k]), k);
  assert.deepEqual(sum.messageRefs, [1, 2, 3]);

  const en = await chat('You are the B2B chat translator. Translate into English.', [{ role: 'user', content: '你好，要 500 个' }]);
  assert.deepEqual(en, { translation: '[EN] 你好，要 500 个', sourceLanguage: 'zh' });
  const zh = await chat('You are the B2B chat translator. Translate into Simplified Chinese.', [{ role: 'user', content: 'Hello' }]);
  assert.deepEqual(zh, { translation: '[ZH] Hello', sourceLanguage: 'en' });
});
