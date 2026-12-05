// 阿里云短信（Dysmsapi 2017-05-25 SendSms）本地模拟服务（中国站 C5-1a，变更 cn-#50）：中国站 staging 与本机演练时，接入包
// messaging-aliyun-sms（连接 aliyun-sms-main 的 endpoint）对接它，买家手机号验证码登录才走得通。只用 Node 22 标准库，状态（收到的短信、故障）在内存。
// 接口与官方同形，只实现接入包用到的部分：
//   POST /   表单正文（RPC 风格，SignatureVersion 1.0，HMAC-SHA1）：Action=SendSms、PhoneNumbers、SignName、TemplateCode、TemplateParam …
//            成功 {Code: "OK", Message: "OK", BizId, RequestId}；错误 {Code, Message, RequestId}（HTTP 状态同官方：参数错 400、签名错 400、密钥不存在 404）
// 控制接口（不是官方接口）：GET /_mock/health；GET /_mock/messages?phone=（最新在前：号码、签名、模板号、模板参数、时间；演示与 E2E 脚本据此取验证码）；
//   POST /_mock/fault {code, status, count}（之后 count 次 SendSms 返回该错误码，count 缺省为不限，{code: ""} 清除）；POST /_mock/reset。
// 验签：设了 ALIYUN_SMS_MOCK_ACCESS_KEY_ID 与 ALIYUN_SMS_MOCK_ACCESS_KEY_SECRET 时按官方算法核对 AccessKeyId 与 Signature；没设时不核对。
// 日志只打印方法、路径、状态码与号码后四位，不打印验证码与密钥。

import http from 'node:http';
import { createHmac, randomUUID } from 'node:crypto';
import { pathToFileURL } from 'node:url';

/** 阿里云 RPC 百分号编码：encodeURIComponent 再补 ! ' ( ) * 四种（与 Java URLEncoder + 替换规则一致）。 */
export function percentEncode(value) {
  return encodeURIComponent(String(value)).replace(/[!'()*]/g, (c) => '%' + c.charCodeAt(0).toString(16).toUpperCase());
}

/** 待签串与签名（SignatureVersion 1.0）：方法&%2F&编码(按名排序的规范化查询串)，密钥 AccessKeySecret&，Base64(HMAC-SHA1)。 */
export function sign(method, params, secret) {
  const canonical = Object.keys(params)
    .filter((k) => k !== 'Signature')
    .sort()
    .map((k) => `${percentEncode(k)}=${percentEncode(params[k])}`)
    .join('&');
  const toSign = `${method}&${percentEncode('/')}&${percentEncode(canonical)}`;
  return createHmac('sha1', `${secret}&`).update(toSign, 'utf8').digest('base64');
}

function maskPhone(p) {
  const s = String(p ?? '');
  return s.length > 4 ? `***${s.slice(-4)}` : '***';
}

const REQUIRED = ['AccessKeyId', 'Action', 'PhoneNumbers', 'SignName', 'TemplateCode', 'Signature', 'SignatureNonce', 'Timestamp'];

export function createMockServer(options = {}) {
  const log = options.log ?? ((line) => console.log(line));
  const keyId = options.accessKeyId ?? process.env.ALIYUN_SMS_MOCK_ACCESS_KEY_ID ?? '';
  const keySecret = options.accessKeySecret ?? process.env.ALIYUN_SMS_MOCK_ACCESS_KEY_SECRET ?? '';
  const state = { messages: [], fault: null, nonces: new Set() };

  function reply(status, body) {
    return { status, body: { RequestId: randomUUID().toUpperCase(), ...body } };
  }

  function sendSms(params) {
    if (params.Action !== 'SendSms') return reply(400, { Code: 'InvalidAction.NotFound', Message: `Specified api is not found` });
    const missing = REQUIRED.find((k) => !params[k]);
    if (missing) return reply(400, { Code: 'MissingParameter', Message: `${missing} is mandatory for this action.` });
    if (keyId && keySecret) {
      if (params.AccessKeyId !== keyId) return reply(404, { Code: 'InvalidAccessKeyId.NotFound', Message: 'Specified access key is not found.' });
      if (sign('POST', params, keySecret) !== params.Signature) {
        return reply(400, { Code: 'SignatureDoesNotMatch', Message: 'Specified signature is not matched with our calculation.' });
      }
    }
    if (state.nonces.has(params.SignatureNonce)) {
      return reply(400, { Code: 'SignatureNonceUsed', Message: 'Specified signature nonce was used already.' });
    }
    state.nonces.add(params.SignatureNonce);
    if (state.fault && state.fault.code) {
      const f = state.fault;
      if (f.count !== undefined) {
        f.count -= 1;
        if (f.count <= 0) state.fault = null;
      }
      return reply(f.status || 200, { Code: f.code, Message: `mock fault ${f.code}` });
    }
    let templateParam = {};
    if (params.TemplateParam) {
      try {
        templateParam = JSON.parse(params.TemplateParam);
      } catch {
        return reply(400, { Code: 'isv.INVALID_JSON_PARAM', Message: 'JSON参数不合法' });
      }
    }
    const phones = String(params.PhoneNumbers).split(',').map((p) => p.trim()).filter(Boolean);
    if (phones.some((p) => !/^\d{6,15}$/.test(p))) return reply(200, { Code: 'isv.MOBILE_NUMBER_ILLEGAL', Message: '非法手机号' });
    const bizId = `${Date.now()}^${Math.floor(Math.random() * 1e9)}`;
    for (const phone of phones) {
      state.messages.unshift({
        bizId,
        phone,
        signName: params.SignName,
        templateCode: params.TemplateCode,
        templateParam,
        at: new Date().toISOString(),
      });
    }
    state.messages.length = Math.min(state.messages.length, 500);
    log(`sms ${params.TemplateCode} -> ${phones.map(maskPhone).join(',')}`);
    return reply(200, { Code: 'OK', Message: 'OK', BizId: bizId });
  }

  function control(method, url, body) {
    if (method === 'GET' && url.pathname === '/_mock/health') return { status: 200, body: { status: 'UP' } };
    if (method === 'GET' && url.pathname === '/_mock/messages') {
      const phone = url.searchParams.get('phone');
      const list = phone ? state.messages.filter((m) => m.phone === phone || `86${m.phone}` === phone || m.phone === phone.replace(/^\+?86/, '')) : state.messages;
      return { status: 200, body: { messages: list } };
    }
    if (method === 'POST' && url.pathname === '/_mock/fault') {
      state.fault = body && body.code ? { code: String(body.code), status: Number(body.status) || 200, count: body.count === undefined ? undefined : Number(body.count) } : null;
      return { status: 200, body: { fault: state.fault } };
    }
    if (method === 'POST' && url.pathname === '/_mock/reset') {
      state.messages = [];
      state.fault = null;
      state.nonces.clear();
      return { status: 200, body: { reset: true } };
    }
    return null;
  }

  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8');
      const url = new URL(req.url, 'http://localhost');
      let out;
      try {
        if (url.pathname.startsWith('/_mock/')) {
          let body = {};
          if (raw) {
            try {
              body = JSON.parse(raw);
            } catch {
              body = {};
            }
          }
          out = control(req.method, url, body) ?? { status: 404, body: { error: 'not found' } };
        } else if (req.method === 'POST' && url.pathname === '/') {
          out = sendSms(Object.fromEntries(new URLSearchParams(raw)));
        } else {
          out = reply(404, { Code: 'InvalidAction.NotFound', Message: 'Specified api is not found' });
        }
      } catch (e) {
        out = reply(500, { Code: 'InternalError', Message: 'mock internal error' });
      }
      res.writeHead(out.status, { 'content-type': 'application/json;charset=utf-8' });
      res.end(JSON.stringify(out.body));
      if (!url.pathname.startsWith('/_mock/health')) log(`${req.method} ${url.pathname} ${out.status}`);
    });
  });

  return { server, state, close: () => new Promise((resolve) => server.close(resolve)) };
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const port = Number(process.env.PORT || 12121);
  createMockServer().server.listen(port, '0.0.0.0', () => console.log(`aliyun-sms-mock listening on ${port}`));
}
