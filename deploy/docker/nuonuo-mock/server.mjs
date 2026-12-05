// 诺诺开放平台（电子发票，自用型应用）本地模拟服务（中国站 C5-1d，变更 cn-#50）：中国站 staging 与本机演练时，接入包 invoice-nuonuo
// （连接 nuonuo-main 的 base-url 填 /open/v1/services、token-url 填 /accessToken）对接它，开票申请 → 开具 → 查询才走得通。
// 只用 Node 22 标准库，状态在内存（重启清空）。只实现接入包用到的部分，报文与官方同形：
//   POST /accessToken（表单 client_id、client_secret、grant_type=client_credentials）  换 accessToken（24 小时；计次，诺诺限 30 天 50 次）
//   POST /open/v1/services?senid=&nonce=&timestamp=&appkey=   请求头 X-Nuonuo-Sign、accessToken、userTax、method：
//     nuonuo.OpeMplatform.requestBillingNew   开蓝票（受理即回 E0000 与流水号；NUONUO_MOCK_ISSUE_DELAY_MS 后开具成功；订单号重复 E9106）
//     nuonuo.OpeMplatform.queryInvoiceResult  按订单号 / 流水号查询（20 开具中、2 已开具、22 失败）
// 签名：设了 NUONUO_MOCK_APP_SECRET 时按官方算法核对 X-Nuonuo-Sign = Base64(HmacSHA1(appSecret,
//   "a=services&l=v1&p=open&k=<appKey>&i=<senid>&n=<nonce>&t=<timestamp>&f=<body>"))；设了 NUONUO_MOCK_APP_KEY 时核对 appkey 与 client_id；
//   设了 NUONUO_MOCK_SELLER_TAX_NO 时核对请求头 userTax 与 salerTaxNum。签名不对、令牌不对的错误码（070301 / 070314）为模拟服务的取值，
//   接入包按 0703 前缀归为鉴权失败。
// 控制接口（不是诺诺接口）：GET /_mock/health；GET /_mock/invoices；POST /_mock/invoices/{orderNo}/result?status=2|22&reason=；
//   GET /_mock/invoices/{serial}.pdf（版式文件占位）；POST /_mock/fault {method, code, describe, count}；POST /_mock/reset；GET /_mock/tokens。
// 日志只打印接口名、结果码与订单号，不打印购方名称、税号、手机号与邮箱。

import http from 'node:http';
import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { pathToFileURL } from 'node:url';

export const ISSUE = 'nuonuo.OpeMplatform.requestBillingNew';
export const QUERY = 'nuonuo.OpeMplatform.queryInvoiceResult';

export function sign(appSecret, appKey, senid, nonce, timestamp, body) {
  const content = `a=services&l=v1&p=open&k=${appKey}&i=${senid}&n=${nonce}&t=${timestamp}&f=${body}`;
  return createHmac('sha1', appSecret).update(content, 'utf8').digest('base64');
}

const safeEqual = (a, b) => {
  const x = Buffer.from(String(a ?? ''));
  const y = Buffer.from(String(b ?? ''));
  return x.length === y.length && timingSafeEqual(x, y);
};

const BEIJING_MS = 8 * 3600 * 1000;
const beijing = (ms) => new Date(ms + BEIJING_MS).toISOString().slice(0, 19).replace('T', ' ');
const cents = (v) => (/^-?\d+(\.\d{1,2})?$/.test(String(v ?? '')) ? Math.round(Number(v) * 100) : NaN);

// 单页 PDF 占位（只说明这是模拟发票）
const PDF = Buffer.from(
  '%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Kids[3 0 R]/Count 1>>endobj\n' +
    '3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 420]/Contents 4 0 R/Resources<</Font<</F1 5 0 R>>>>>>endobj\n' +
    '4 0 obj<</Length 52>>stream\nBT /F1 18 Tf 60 300 Td (MOCK E-INVOICE - NOT VALID) Tj ET\nendstream endobj\n' +
    '5 0 obj<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>endobj\ntrailer<</Root 1 0 R>>\n%%EOF\n',
);

export function createMockServer(options = {}) {
  const env = process.env;
  const log = options.log ?? ((line) => console.log(line));
  const now = options.now ?? (() => Date.now());
  const appKey = options.appKey ?? env.NUONUO_MOCK_APP_KEY ?? '';
  const appSecret = options.appSecret ?? env.NUONUO_MOCK_APP_SECRET ?? '';
  const sellerTaxNo = options.sellerTaxNo ?? env.NUONUO_MOCK_SELLER_TAX_NO ?? '';
  const issueDelay = Number(options.issueDelayMs ?? env.NUONUO_MOCK_ISSUE_DELAY_MS ?? 3000);
  const publicUrl = options.publicUrl ?? env.NUONUO_MOCK_PUBLIC_URL ?? '';
  const timers = new Set();

  const fresh = () => ({ invoices: new Map(), tokens: new Map(), tokenCount: 0, faults: new Map(), seq: 0 });
  let state = fresh();

  function fault(method) {
    const f = state.faults.get(method);
    if (!f || f.count === 0) return null;
    if (f.count > 0) f.count -= 1;
    return { code: f.code, describe: f.describe || 'mock fault', result: null };
  }

  function issue(body, userTax, host) {
    const o = body?.order;
    if (!o || typeof o !== 'object') return { code: 'E9101', describe: 'order 不能为空', result: null };
    for (const k of ['buyerName', 'salerTaxNum', 'clerk', 'orderNo', 'invoiceDate', 'invoiceType', 'invoiceLine']) {
      if (!o[k]) return { code: 'E9101', describe: `${k} 不能为空`, result: null };
    }
    if (o.salerTaxNum !== userTax) return { code: 'E9102', describe: '销方税号与请求头 userTax 不一致', result: null };
    if (sellerTaxNo && o.salerTaxNum !== sellerTaxNo) return { code: 'E9102', describe: '销方税号未授权', result: null };
    if (!['pc', 'bs'].includes(o.invoiceLine)) return { code: 'E9101', describe: 'invoiceLine 只支持 pc / bs', result: null };
    if (o.invoiceLine === 'bs' && !o.buyerTaxNum) return { code: 'E9103', describe: '专票购方税号不能为空', result: null };
    const lines = Array.isArray(o.invoiceDetail) ? o.invoiceDetail : [];
    if (lines.length === 0) return { code: 'E9101', describe: 'invoiceDetail 不能为空', result: null };
    let total = 0;
    let tax = 0;
    for (const [i, d] of lines.entries()) {
      if (!d.goodsName || !/^\d{19}$/.test(String(d.goodsCode ?? ''))) return { code: 'E9104', describe: `第 ${i + 1} 行商品编码须为 19 位税收分类编码`, result: null };
      const inc = cents(d.taxIncludedAmount);
      const exc = cents(d.taxExcludedAmount);
      const t = cents(d.tax);
      if (!(inc >= 0) || !(exc >= 0) || !(t >= 0) || inc !== exc + t) return { code: 'E9104', describe: `第 ${i + 1} 行金额不平：含税金额应等于不含税金额加税额`, result: null };
      if (!/^0(\.\d+)?$|^1$/.test(String(d.taxRate ?? ''))) return { code: 'E9104', describe: `第 ${i + 1} 行税率格式不对`, result: null };
      total += inc;
      tax += t;
    }
    if (state.invoices.has(o.orderNo)) return { code: 'E9106', describe: '订单编号重复', result: null };
    state.seq += 1;
    const inv = {
      orderNo: o.orderNo, serialNo: `${beijing(now()).replace(/\D/g, '').slice(2, 14)}${String(state.seq).padStart(8, '0')}`, status: '20',
      invoiceLine: o.invoiceLine, total, tax, lines: lines.length, createdAt: now(), host, pushMode: o.pushMode ?? null,
    };
    state.invoices.set(inv.orderNo, inv);
    if (issueDelay >= 0) {
      const t = setTimeout(() => {
        timers.delete(t);
        if (inv.status === '20') finish(inv, '2');
      }, issueDelay);
      timers.add(t);
    }
    log(`issue ${inv.orderNo} accepted ${inv.serialNo}`);
    return { code: 'E0000', describe: '开票提交成功', result: { invoiceSerialNum: inv.serialNo } };
  }

  function finish(inv, status, reason) {
    inv.status = status;
    if (status === '2') {
      inv.invoiceNo = `26${String(330000 + (state.seq % 1000))}${beijing(now()).replace(/\D/g, '').slice(2, 8)}${String(state.seq).padStart(6, '0')}`.slice(0, 20).padEnd(20, '0');
      inv.invoiceTime = now();
    } else {
      inv.failCause = reason || '模拟开具失败';
    }
    log(`invoice ${inv.orderNo} -> ${status}`);
  }

  function view(inv) {
    const base = publicUrl || `http://${inv.host}`;
    const out = {
      serialNo: inv.serialNo, orderNo: inv.orderNo, status: inv.status,
      statusMsg: { 20: '开票中', 2: '开票完成', 22: '开票失败' }[inv.status] ?? inv.status,
      invoiceKind: inv.invoiceLine === 'bs' ? '数电专票' : '数电普票',
      orderAmount: (inv.total / 100).toFixed(2), taxAmount: (inv.tax / 100).toFixed(2), exTaxAmount: ((inv.total - inv.tax) / 100).toFixed(2),
    };
    if (inv.status === '2') {
      Object.assign(out, {
        allElectronicInvoiceNumber: inv.invoiceNo, invoiceTime: String(inv.invoiceTime),
        pdfUrl: `${base.replace(/\/$/, '')}/_mock/invoices/${inv.serialNo}.pdf`, ofdUrl: `${base.replace(/\/$/, '')}/_mock/invoices/${inv.serialNo}.ofd`,
      });
    }
    if (inv.status === '22') out.failCause = inv.failCause;
    return out;
  }

  function query(body) {
    const orderNos = Array.isArray(body?.orderNos) ? body.orderNos : [];
    const serialNos = Array.isArray(body?.serialNos) ? body.serialNos : [];
    if (orderNos.length === 0 && serialNos.length === 0) return { code: 'E9101', describe: 'orderNos 与 serialNos 不能同时为空', result: null };
    const hits = [...state.invoices.values()].filter((i) => orderNos.includes(i.orderNo) || serialNos.includes(i.serialNo));
    return { code: 'E0000', describe: '查询成功', result: hits.map(view) };
  }

  async function readBody(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    return Buffer.concat(chunks).toString('utf8');
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const path = url.pathname;
    const send = (status, body, type = 'application/json;charset=utf-8') => {
      const buf = Buffer.isBuffer(body) ? body : Buffer.from(typeof body === 'string' ? body : JSON.stringify(body));
      res.writeHead(status, { 'Content-Type': type, 'Content-Length': buf.length });
      res.end(buf);
    };
    let m;
    try {
      const text = await readBody(req);
      if (req.method === 'POST' && path === '/accessToken') {
        const f = Object.fromEntries(new URLSearchParams(text));
        if (f.grant_type !== 'client_credentials') return send(400, { error: 'unsupported_grant_type' });
        if ((appKey && f.client_id !== appKey) || (appSecret && !safeEqual(f.client_secret, appSecret))) return send(401, { error: 'invalid_client' });
        const token = randomBytes(16).toString('hex');
        state.tokens.set(token, now() + 86400 * 1000);
        state.tokenCount += 1;
        log(`accessToken #${state.tokenCount}`);
        return send(200, { access_token: token, expires_in: 86400 });
      }
      if (req.method === 'POST' && path === '/open/v1/services') {
        const method = req.headers.method ?? '';
        const reject = (code, describe) => {
          log(`${method} ${code}`);
          return send(200, { code, describe, result: null });
        };
        const expires = state.tokens.get(req.headers.accesstoken ?? '');
        if (!expires || expires < now()) return reject('070314', 'accessToken 无效或已过期');
        if (appKey && url.searchParams.get('appkey') !== appKey) return reject('070302', 'appKey 不存在');
        if (appSecret) {
          const expected = sign(appSecret, url.searchParams.get('appkey') ?? '', url.searchParams.get('senid') ?? '', url.searchParams.get('nonce') ?? '',
            url.searchParams.get('timestamp') ?? '', text);
          if (!safeEqual(req.headers['x-nuonuo-sign'], expected)) return reject('070301', '签名错误');
        }
        if (Math.abs(Math.floor(now() / 1000) - Number(url.searchParams.get('timestamp'))) > 600) return reject('070303', '时间戳超出范围');
        let body;
        try {
          body = JSON.parse(text);
        } catch {
          return reject('E9101', '请求体不是 JSON');
        }
        const f = fault(method);
        if (f) return reject(f.code, f.describe);
        const out = method === ISSUE ? issue(body, req.headers.usertax ?? '', req.headers.host)
          : method === QUERY ? query(body)
            : { code: '070401', describe: '接口不存在', result: null };
        if (method !== ISSUE) log(`${method} ${out.code}`);
        return send(200, out);
      }
      // ---- 控制接口 ----
      if (req.method === 'GET' && path === '/_mock/health') return send(200, { status: 'ok' });
      if (req.method === 'GET' && path === '/_mock/invoices') return send(200, { invoices: [...state.invoices.values()].map(view) });
      if (req.method === 'GET' && path === '/_mock/tokens') return send(200, { issued: state.tokenCount });
      if (req.method === 'GET' && (m = path.match(/^\/_mock\/invoices\/(\d+)\.(pdf|ofd)$/))) {
        return [...state.invoices.values()].some((i) => i.serialNo === m[1] && i.status === '2') ? send(200, PDF, 'application/pdf') : send(404, { error: 'not found' });
      }
      if (req.method === 'POST' && (m = path.match(/^\/_mock\/invoices\/([^/]+)\/result$/))) {
        const inv = state.invoices.get(decodeURIComponent(m[1]));
        if (!inv) return send(404, { error: 'invoice not found' });
        const status = url.searchParams.get('status') ?? '2';
        if (!['2', '22'].includes(status)) return send(400, { error: 'status 须为 2 或 22' });
        finish(inv, status, url.searchParams.get('reason'));
        return send(200, view(inv));
      }
      if (req.method === 'POST' && path === '/_mock/fault') {
        const b = JSON.parse(text || '{}');
        if (!b.method) return send(400, { error: 'method 必填' });
        if (b.code) state.faults.set(b.method, { code: String(b.code), describe: String(b.describe ?? ''), count: Number.isInteger(b.count) ? b.count : -1 });
        else state.faults.delete(b.method);
        return send(200, { faults: Object.fromEntries(state.faults) });
      }
      if (req.method === 'POST' && path === '/_mock/reset') {
        state = fresh();
        return send(200, { reset: true });
      }
      return send(404, { error: 'no route' });
    } catch (e) {
      log(`${req.method} ${path} 500 ${e.message}`);
      return send(500, { error: e.message });
    }
  });
  const close = server.close.bind(server);
  server.close = (cb) => {
    for (const t of timers) clearTimeout(t);
    timers.clear();
    return close(cb);
  };
  return server;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const port = Number(process.env.PORT ?? 12124);
  createMockServer().listen(port, () => console.log(`nuonuo-mock listening on ${port}`));
}
