// 快递鸟（技术文档 v6.0）本地模拟服务（中国站 C5-1b，变更 cn-#50）：中国站 staging 与本机演练时，接入包 logistics-kdniao
// （连接 kdniao-sf 的 base-url 填本服务地址，所有接口都发到这里）对接它，打单、取面单、取消、轨迹订阅 / 查询与推送才走得通。
// 只用 Node 22 标准库，状态（订单、运单、轨迹、推送记录）在内存。只实现接入包用到的部分：
//   POST 任意路径  表单 RequestData（JSON 原文）、EBusinessID、RequestType、DataSign、DataType=2，按 RequestType 分派：
//     1007 电子面单下单（同一 OrderCode 再下单回 ResultCode 106 与第一次的运单号；IsNotice = 0 时 StartDate / EndDate 必填）；
//     1157 取面单文件地址（只有顺丰、下单时传了 LogisticsRouteCode = OPEN、下单后 24 小时内）；1147 取消（已揽收的被拒）；
//     8008 / 1008 订阅轨迹、8001 / 1002 即时查询（顺丰、中通须带手机号后四位 CustomerName，其他公司不可传）。应答一律 HTTP 200，以 Success / ResultCode 表示结果。
//   GET /_mock/labels/<运单号>.pdf  面单 PDF（1157 返回的 TemplateUrl 指向这里）。
// 控制接口（不是快递鸟接口）：GET /_mock/health；GET /_mock/orders；GET /_mock/pushes（最近的推送结果）；
//   POST /_mock/tracks/<运单号>/advance?state=1|2|202|3|404…&station=&location=&type=101|102  给运单加一条轨迹并推送到 KDNIAO_MOCK_PUSH_URL
//     （type 缺省：经 8008 订阅的 102、其余 101，是模拟服务的取值）；
//   POST /_mock/fault {code, reason, count}（之后 count 次 1007 回该 ResultCode，如 201 地址不全、204 余额不足；{code: ""} 清除）；POST /_mock/reset。
// 即时配送（cn-#170，接口文档 V20260409，instant.mjs）：表单字段是小驼峰 requestData、customerCode、interfaceType、dataSign，按 interfaceType 分派 2201–2205；
//   控制接口 GET /_mock/instant/orders；POST /_mock/instant/orders/<快递鸟单号>/advance?status=201|202|300|401|402|500|600|206…（改状态并推送到下单时的 notifyUrl）；
//   POST /_mock/instant/fault {type, code, reason, count}。
// 验签：设了 KDNIAO_MOCK_API_KEY 时按文档算法 Base64(小写十六进制 MD5(RequestData + ApiKey)) 核对 DataSign，推送也用它签名；
//   设了 KDNIAO_MOCK_EBUSINESS_ID 时核对 EBusinessID。签名或用户 ID 不符回 ResultCode 104（模拟服务的取值；接入包按鉴权失败处理）。
// 日志只打印方法、路径、结果码与运单号，不打印收寄件人。

import http from 'node:http';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { createInstant } from './instant.mjs';

/** DataSign = Base64(小写十六进制 MD5(RequestData 原文 + ApiKey))，UTF-8（技术文档 §2.2）。 */
export function dataSign(requestData, apiKey) {
  const hex = createHash('md5').update(requestData + apiKey, 'utf8').digest('hex');
  return Buffer.from(hex, 'utf8').toString('base64');
}

/** 北京时间 yyyy-MM-dd HH:mm:ss。 */
export function beijingTime(ms) {
  const d = new Date(ms + 8 * 3600 * 1000);
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getUTCFullYear()}-${p(d.getUTCMonth() + 1)}-${p(d.getUTCDate())} ${p(d.getUTCHours())}:${p(d.getUTCMinutes())}:${p(d.getUTCSeconds())}`;
}

function parseForm(text) {
  const out = {};
  for (const pair of text.split('&')) {
    if (!pair) continue;
    const i = pair.indexOf('=');
    const k = i < 0 ? pair : pair.slice(0, i);
    const v = i < 0 ? '' : pair.slice(i + 1);
    out[decodeURIComponent(k.replace(/\+/g, ' '))] = decodeURIComponent(v.replace(/\+/g, ' '));
  }
  return out;
}

function formEncode(obj) {
  return Object.entries(obj)
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`)
    .join('&');
}

/** 最小的单页 PDF（面单占位），内容带运单号。 */
export function labelPdf(no) {
  const stream = `BT /F1 14 Tf 20 120 Td (KDNIAO MOCK ${no}) Tj ET`;
  const objs = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Kids [3 0 R] /Count 1 >>',
    '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 283 425] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>',
    `<< /Length ${stream.length} >>\nstream\n${stream}\nendstream`,
    '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>',
  ];
  let pdf = '%PDF-1.4\n';
  const offsets = [];
  objs.forEach((o, i) => {
    offsets.push(pdf.length);
    pdf += `${i + 1} 0 obj\n${o}\nendobj\n`;
  });
  const xref = pdf.length;
  pdf += `xref\n0 ${objs.length + 1}\n0000000000 65535 f \n`;
  for (const off of offsets) pdf += `${String(off).padStart(10, '0')} 00000 n \n`;
  pdf += `trailer\n<< /Size ${objs.length + 1} /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
  return Buffer.from(pdf, 'latin1');
}

/** 轨迹状态码的默认描述（与接入包 KdniaoCodec.status 的映射对应）。 */
const STATION = {
  1: '快递员已揽收',
  2: '快件运输中',
  201: '快件已到达分拣中心',
  202: '快递员正在派件',
  211: '快件已放入驿站',
  3: '快件已签收',
  301: '本人签收',
  404: '收件人拒收，快件退回',
  4: '快件异常',
};

/** 查轨迹必须带手机号后四位的快递公司。 */
const PHONE_TAIL = new Set(['SF', 'ZTO']);
/** 1157 的有效期：下单后 24 小时。 */
const LABEL_TTL_MS = 24 * 3600 * 1000;
const DATE_TIME = /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/;

const PARTY_FIELDS = ['Name', 'ProvinceName', 'CityName', 'Address'];

export function createMockServer(options = {}) {
  const log = options.log ?? ((line) => console.log(line));
  const apiKey = options.apiKey ?? process.env.KDNIAO_MOCK_API_KEY ?? '';
  const eBusinessId = options.eBusinessId ?? process.env.KDNIAO_MOCK_EBUSINESS_ID ?? '';
  const pushUrl = options.pushUrl ?? process.env.KDNIAO_MOCK_PUSH_URL ?? '';
  const now = options.now ?? (() => Date.now());
  const fresh = () => ({
    orders: new Map(), // OrderCode → {orderCode, shipper, logisticCode, cancelled, notice, at}
    tracks: new Map(), // LogisticCode → {shipper, logisticCode, orderCode, customerName, type, state, traces}
    pushes: [],
    fault: null,
    // 运单号从当前秒数 × 100 起编：容器重启或 /_mock/reset 后不会再发出平台库里已有的运单号（package.uk_tracking），每秒最多 100 单
    seq: Math.floor(now() / 1000) * 100,
  });
  let state = fresh();
  const instant = createInstant({ apiKey, customerCode: eBusinessId, now, log, sign: dataSign, time: beijingTime, formEncode });

  const result = (success, code, extra = {}) => ({
    EBusinessID: eBusinessId,
    Success: success,
    ResultCode: code,
    Reason: success ? '' : `mock ${code}`,
    ...extra,
  });

  function nextWaybill(shipper) {
    state.seq += 1;
    const n = String(state.seq).padStart(12, '0');
    return shipper === 'SF' ? `SF${n}` : `7${n}`;
  }

  function track(shipper, logisticCode, orderCode = '') {
    let t = state.tracks.get(logisticCode);
    if (!t) {
      t = { shipper, logisticCode, orderCode, customerName: '', type: '101', state: '0', traces: [] };
      state.tracks.set(logisticCode, t);
    }
    return t;
  }

  function eorder(data) {
    const missing = ['OrderCode', 'ShipperCode'].find((k) => !data[k]);
    if (missing) return result(false, '101', { Reason: `${missing} 不能为空` });
    for (const side of ['Sender', 'Receiver']) {
      const p = data[side] ?? {};
      const bad = PARTY_FIELDS.find((k) => !p[k]) ?? (!p.Mobile && !p.Tel ? 'Mobile' : null);
      if (bad) return result(false, '101', { Reason: `${side}.${bad} 不能为空` });
    }
    const notice = data.IsNotice === 0 || data.IsNotice === '0';
    if (notice) {
      const bad = ['StartDate', 'EndDate'].find((k) => !DATE_TIME.test(data[k] ?? ''));
      if (bad) return result(false, '101', { Reason: `IsNotice 为 0 时 ${bad} 必填` });
      if (data.StartDate >= data.EndDate) return result(false, '101', { Reason: 'StartDate 须早于 EndDate' });
    }
    const existing = state.orders.get(data.OrderCode);
    if (existing) {
      // 文档：重复订单号返回第一次的结果
      return result(false, '106', {
        Reason: '订单号已存在',
        Order: { OrderCode: existing.orderCode, ShipperCode: existing.shipper, LogisticCode: existing.logisticCode },
      });
    }
    if (state.fault && state.fault.count !== 0) {
      if (state.fault.count > 0) state.fault.count -= 1;
      return result(false, state.fault.code, { Reason: state.fault.reason || `mock ${state.fault.code}` });
    }
    const logisticCode = nextWaybill(data.ShipperCode);
    state.orders.set(data.OrderCode, {
      orderCode: data.OrderCode,
      shipper: data.ShipperCode,
      logisticCode,
      cancelled: false,
      notice,
      pdf: data.ShipperCode === 'SF' && data.LogisticsRouteCode === 'OPEN',
      at: new Date(now()).toISOString(),
    });
    // 下单成功自动订阅轨迹（文档）
    track(data.ShipperCode, logisticCode, data.OrderCode);
    return result(true, '100', {
      Order: { OrderCode: data.OrderCode, ShipperCode: data.ShipperCode, LogisticCode: logisticCode },
      PrintTemplate: `<html><body>KDNIAO MOCK ${logisticCode}</body></html>`,
    });
  }

  function findByWaybill(no) {
    return [...state.orders.values()].find((o) => o.logisticCode === no);
  }

  function template(data, base) {
    const no = data.LogisticCode || data.Data?.[0]?.LogisticCode;
    const order = findByWaybill(no);
    if (!order) return result(false, '101', { Reason: '运单号不存在' });
    if (order.shipper !== 'SF') return result(false, '101', { Reason: '仅支持顺丰' });
    if (!order.pdf) return result(false, '105', { Reason: '下单未使用 PDF 模式（LogisticsRouteCode=OPEN）' });
    if (now() - Date.parse(order.at) > LABEL_TTL_MS) return result(false, '105', { Reason: '面单文件已过期' });
    return result(true, '100', {
      Order: {
        OrderCode: order.orderCode,
        LogisticCode: no,
        TemplateData: [{ WaybillType: '1', TemplateUrl: `${base}/_mock/labels/${encodeURIComponent(no)}.pdf` }],
      },
    });
  }

  function cancel(data) {
    const order = state.orders.get(data.OrderCode);
    if (!order || order.logisticCode !== data.ExpNo) return result(false, '101', { Reason: '订单不存在' });
    const t = state.tracks.get(order.logisticCode);
    if (t && t.state !== '0') return result(false, '209', { Reason: '已揽件，不能取消' });
    order.cancelled = true;
    return result(true, '100');
  }

  function phoneTailError(data) {
    if (PHONE_TAIL.has(data.ShipperCode)) {
      return /^\d{4}$/.test(data.CustomerName ?? '') ? null : `${data.ShipperCode} 需传寄件人或收件人手机号后四位`;
    }
    return data.CustomerName ? `${data.ShipperCode} 不可传 CustomerName` : null;
  }

  function subscribe(type, data) {
    if (!data.ShipperCode || !data.LogisticCode) {
      return result(false, '101', { Reason: 'ShipperCode、LogisticCode 不能为空' });
    }
    const bad = phoneTailError(data);
    if (bad) return result(false, '101', { Reason: bad });
    const t = track(data.ShipperCode, data.LogisticCode);
    t.customerName = data.CustomerName ?? '';
    t.type = type === '8008' ? '102' : '101';
    return result(true, '100', { UpdateTime: beijingTime(now()) });
  }

  function item(t) {
    return {
      EBusinessID: eBusinessId,
      OrderCode: t.orderCode,
      ShipperCode: t.shipper,
      LogisticCode: t.logisticCode,
      Success: t.traces.length > 0,
      Reason: t.traces.length > 0 ? '' : '暂无轨迹信息',
      State: t.state.slice(0, 1),
      StateEx: t.state,
      Location: t.traces.at(-1)?.Location ?? '',
      Traces: t.traces,
    };
  }

  function query(data) {
    const bad = phoneTailError(data);
    if (bad) return result(false, '101', { Reason: bad });
    const t = state.tracks.get(data.LogisticCode);
    if (!t) {
      return {
        EBusinessID: eBusinessId,
        ShipperCode: data.ShipperCode ?? '',
        LogisticCode: data.LogisticCode ?? '',
        Success: false,
        Reason: '暂无轨迹信息',
        State: '0',
        Traces: [],
      };
    }
    return item(t);
  }

  async function push(t, type) {
    if (!pushUrl) return { delivered: false, reason: 'KDNIAO_MOCK_PUSH_URL not set' };
    const requestData = JSON.stringify({ PushTime: beijingTime(now()), EBusinessID: eBusinessId, Count: '1', Data: [item(t)] });
    const body = formEncode({ RequestData: requestData, DataSign: apiKey ? dataSign(requestData, apiKey) : '', RequestType: type });
    const record = { logisticCode: t.logisticCode, state: t.state, type, at: new Date(now()).toISOString() };
    try {
      const res = await fetch(pushUrl, {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=utf-8' },
        body,
        signal: AbortSignal.timeout(5000),
      });
      record.statusCode = res.status;
      record.ack = (await res.text()).slice(0, 300);
      try {
        record.delivered = res.ok && JSON.parse(record.ack).Success === true;
      } catch {
        record.delivered = false;
      }
    } catch (e) {
      record.delivered = false;
      record.error = String(e?.message ?? e);
    }
    state.pushes.unshift(record);
    state.pushes.length = Math.min(state.pushes.length, 100);
    log(`push ${type} ${t.logisticCode} state=${t.state} -> ${record.statusCode ?? record.error}`);
    return record;
  }

  async function readBody(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    return Buffer.concat(chunks).toString('utf8');
  }

  async function route(req, url) {
    const path = url.pathname;
    let m;
    if (req.method === 'GET' && path === '/_mock/health') return [200, { status: 'ok' }];
    if (req.method === 'GET' && path === '/_mock/orders') {
      return [200, { orders: [...state.orders.values()].map((o) => ({ ...o, state: state.tracks.get(o.logisticCode)?.state ?? '0' })) }];
    }
    if (req.method === 'GET' && path === '/_mock/pushes') return [200, { pushes: state.pushes }];
    if (req.method === 'POST' && path === '/_mock/reset') {
      state = fresh();
      instant.reset();
      return [200, { reset: true }];
    }
    if (req.method === 'POST' && path === '/_mock/fault') {
      let b;
      try {
        b = JSON.parse((await readBody(req)) || '{}');
      } catch {
        return [400, { error: 'body must be json' }];
      }
      state.fault = b.code
        ? { code: String(b.code), reason: String(b.reason ?? ''), count: Number.isInteger(b.count) ? b.count : -1 }
        : null;
      return [200, { fault: state.fault }];
    }
    if (req.method === 'GET' && (m = path.match(/^\/_mock\/labels\/([^/]+)\.pdf$/))) {
      const no = decodeURIComponent(m[1]);
      if (!findByWaybill(no)) return [404, { error: 'label not found' }];
      return [200, labelPdf(no), 'application/pdf'];
    }
    if (req.method === 'POST' && (m = path.match(/^\/_mock\/tracks\/([^/]+)\/advance$/))) {
      const t = state.tracks.get(decodeURIComponent(m[1]));
      if (!t) return [404, { error: 'tracking not found' }];
      const code = url.searchParams.get('state') || '2';
      if (!/^\d{1,3}$/.test(code)) return [400, { error: 'state must be a kdniao state code' }];
      const type = url.searchParams.get('type') || t.type;
      if (!['101', '102'].includes(type)) return [400, { error: 'type must be 101 or 102' }];
      t.state = code;
      t.traces.push({
        AcceptTime: beijingTime(now()),
        AcceptStation: url.searchParams.get('station') || STATION[code] || '快件状态更新',
        Location: url.searchParams.get('location') || '杭州市',
        Action: code,
      });
      return [200, { track: item(t), push: await push(t, type) }];
    }
    if (path.startsWith('/_mock/instant/')) return instant.control(req.method, url, () => readBody(req));
    if (req.method !== 'POST' || path.startsWith('/_mock/')) return [404, { error: 'not found' }];

    // ---- 快递鸟接口 ----
    const form = parseForm(await readBody(req));
    if (form.interfaceType) return [200, instant.call(form)];
    const type = form.RequestType ?? '';
    if (!form.RequestData || !type) return [200, result(false, '101', { Reason: 'RequestData、RequestType 不能为空' })];
    if (eBusinessId && form.EBusinessID !== eBusinessId) return [200, result(false, '104', { Reason: '用户 ID 不存在' })];
    if (apiKey && form.DataSign !== dataSign(form.RequestData, apiKey)) return [200, result(false, '104', { Reason: '签名错误' })];
    let data;
    try {
      data = JSON.parse(form.RequestData);
    } catch {
      return [200, result(false, '101', { Reason: 'RequestData 不是 JSON' })];
    }
    switch (type) {
      case '1007':
        return [200, eorder(data)];
      case '1157':
        return [200, template(data, `http://${req.headers.host}`)];
      case '1147':
        return [200, cancel(data)];
      case '8008':
      case '1008':
        return [200, subscribe(type, data)];
      case '8001':
      case '1002':
        return [200, query(data)];
      default:
        return [200, result(false, '101', { Reason: `不支持的 RequestType ${type}` })];
    }
  }

  return http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    let status = 500;
    let body;
    let type = 'application/json;charset=utf-8';
    try {
      const r = await route(req, url);
      [status, body] = r;
      if (r[2]) type = r[2];
    } catch (e) {
      body = { error: String(e?.message ?? e) };
    }
    const out = Buffer.isBuffer(body) ? body : Buffer.from(JSON.stringify(body), 'utf8');
    res.writeHead(status, { 'Content-Type': type, 'Content-Length': out.length });
    res.end(out);
    if (url.pathname !== '/_mock/health') {
      const json = body && !Buffer.isBuffer(body) ? body : {};
      log(`${req.method} ${url.pathname} ${status} ${json.ResultCode ?? json.resultCode ?? ''} ${json.Order?.LogisticCode ?? ''}`.trimEnd());
    }
  });
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const port = Number(process.env.PORT ?? 12122);
  createMockServer().listen(port, () => console.log(`kdniao-mock listening on ${port}`));
}
