import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { createMockServer, sign, percentEncode } from './server.mjs';

const KEY_ID = 'mock-key-id';
const SECRET = 'mock-key-secret';
let mock;
let base;

before(async () => {
  mock = createMockServer({ log: () => {}, accessKeyId: KEY_ID, accessKeySecret: SECRET });
  await new Promise((resolve) => mock.server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${mock.server.address().port}`;
});

after(() => mock.close());

let nonce = 0;
function params(extra = {}) {
  const p = {
    AccessKeyId: KEY_ID,
    Action: 'SendSms',
    Format: 'JSON',
    PhoneNumbers: '13800001234',
    RegionId: 'cn-hangzhou',
    SignName: '测试签名',
    SignatureMethod: 'HMAC-SHA1',
    SignatureNonce: `n-${++nonce}`,
    SignatureVersion: '1.0',
    TemplateCode: 'SMS_000000001',
    TemplateParam: JSON.stringify({ code: '123456' }),
    Timestamp: '2026-12-04T08:00:00Z',
    Version: '2017-05-25',
    ...extra,
  };
  p.Signature = sign('POST', p, SECRET);
  return p;
}

async function post(p) {
  const res = await fetch(base + '/', {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded; charset=UTF-8' },
    body: new URLSearchParams(p).toString(),
  });
  return { status: res.status, json: await res.json() };
}

async function call(method, path, body) {
  const res = await fetch(base + path, { method, headers: { 'content-type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
  return { status: res.status, json: await res.json() };
}

test('percentEncode matches the Java signer rules', () => {
  assert.equal(percentEncode('a b*c~d/é'), 'a%20b%2Ac~d%2F%C3%A9');
});

test('signature matches the documented Aliyun example (same vector as AliyunRpcSignerTest)', () => {
  const p = {
    AccessKeyId: 'testId',
    Action: 'SendSms',
    Format: 'XML',
    OutId: '123',
    PhoneNumbers: '15300000001',
    RegionId: 'cn-hangzhou',
    SignName: '阿里云短信测试专用',
    SignatureMethod: 'HMAC-SHA1',
    SignatureNonce: '45e25e9b-0a6f-4070-8c85-2956eda1b466',
    SignatureVersion: '1.0',
    TemplateCode: 'SMS_71390007',
    TemplateParam: '{"customer":"test"}',
    Timestamp: '2017-07-12T02:42:19Z',
    Version: '2017-05-25',
  };
  assert.equal(sign('GET', p, 'testSecret'), 'zJDF+Lrzhj/ThnlvIToysFRq6t4=');
});

test('SendSms with a valid signature is accepted and the code is readable from /_mock/messages', async () => {
  await call('POST', '/_mock/reset');
  const r = await post(params());
  assert.equal(r.status, 200);
  assert.equal(r.json.Code, 'OK');
  assert.ok(r.json.BizId);
  assert.ok(r.json.RequestId);
  const m = await call('GET', '/_mock/messages?phone=%2B8613800001234');
  assert.equal(m.json.messages.length, 1);
  assert.equal(m.json.messages[0].templateParam.code, '123456');
  assert.equal(m.json.messages[0].signName, '测试签名');
});

test('bad signature, unknown key, missing params and reused nonce use the official codes', async () => {
  const bad = params();
  bad.Signature = 'x' + bad.Signature;
  assert.equal((await post(bad)).json.Code, 'SignatureDoesNotMatch');
  const unknown = params({ AccessKeyId: 'other' });
  const u = await post(unknown);
  assert.equal(u.status, 404);
  assert.equal(u.json.Code, 'InvalidAccessKeyId.NotFound');
  const p = params();
  delete p.SignName;
  p.Signature = sign('POST', p, SECRET);
  assert.equal((await post(p)).json.Code, 'MissingParameter');
  const once = params();
  assert.equal((await post(once)).json.Code, 'OK');
  assert.equal((await post(once)).json.Code, 'SignatureNonceUsed');
});

test('fault injection returns the configured code count times', async () => {
  await call('POST', '/_mock/fault', { code: 'isv.BUSINESS_LIMIT_CONTROL', count: 1 });
  assert.equal((await post(params())).json.Code, 'isv.BUSINESS_LIMIT_CONTROL');
  assert.equal((await post(params())).json.Code, 'OK');
  await call('POST', '/_mock/fault', { code: 'Throttling.User', status: 400 });
  const t = await post(params());
  assert.equal(t.status, 400);
  assert.equal(t.json.Code, 'Throttling.User');
  await call('POST', '/_mock/fault', { code: '' });
  assert.equal((await post(params())).json.Code, 'OK');
});

test('illegal phone number is a business rejection with HTTP 200', async () => {
  const r = await post(params({ PhoneNumbers: '12ab' }));
  assert.equal(r.status, 200);
  assert.equal(r.json.Code, 'isv.MOBILE_NUMBER_ILLEGAL');
});
