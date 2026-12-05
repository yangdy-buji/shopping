// 支付宝开放平台（经典网关、公钥模式 RSA2）本地模拟服务（中国站 C5-1c2，变更 cn-#50）：中国站 staging 与本机演练时，接入包 payment-alipay
// （连接 alipay-main 的 gateway-url 填本服务的 /gateway.do）对接它，电脑网站 / 手机网站支付 → 付款 → 异步通知 → 退款 → 对账才走得通。
// 只用 Node 22 标准库，状态在内存（重启清空）。只实现接入包用到的接口，报文与官方同形（一律 HTTP 200，看 code / sub_code）：
//   GET  /gateway.do?method=alipay.trade.page.pay|alipay.trade.wap.pay&…   买家浏览器打开的支付页（验签、建交易、显示「确认付款」）
//   POST /gateway.do  method=alipay.trade.query | alipay.trade.close | alipay.trade.refund | alipay.trade.fastpay.refund.query
//                            | alipay.data.dataservice.bill.downloadurl.query
//   GET  /_bill/<token>.zip                                                   账单下载（zip 内两个 GBK CSV：业务明细、业务明细(汇总)）
// 签名：设了 ALIPAY_MOCK_APP_PUBLIC_KEY 时按官方算法验请求签名（除 sign 外参数按键名排序 k=v&…，SHA256withRSA），不对回 40002 isv.invalid-signature；
//   应答对应答节点的 JSON 原文用 ALIPAY_MOCK_PRIVATE_KEY（支付宝私钥，对应平台配置的支付宝公钥）签名；异步通知（表单）同样签名（排除 sign、sign_type）。
//   设了 ALIPAY_MOCK_APP_ID 时核对 app_id。密钥可以是 PEM，也可以是单行 Base64 DER（私钥 PKCS#8、公钥 SPKI）；没给支付宝私钥时启动临时生成（只适合单测）。
// 异步通知发到支付页请求里的 notify_url（官方要求公网；模拟服务也接受容器内 http 地址），期望应答 success。
// 控制接口（不是支付宝接口）：GET /_mock/health；GET /_mock/trades；GET /_mock/pay（已打开支付页、待付款交易的付款页）；
//   POST /_mock/trades/{out_trade_no}/pay?notify=false  模拟买家付款（交易须已由支付页建立）；GET /_mock/notifications；
//   POST /_mock/fault {method, code, subCode, count}；POST /_mock/reset；GET /_mock/bill-csv?date=（账单明细的 UTF-8 文本，排查用）。
// 日志只打印方法、接口名、结果码与单号，不打印买家账号与密钥。

import http from 'node:http';
import zlib from 'node:zlib';
import { createPrivateKey, createPublicKey, generateKeyPairSync, randomBytes, sign, verify } from 'node:crypto';
import { pathToFileURL } from 'node:url';

export function privateKeyOf(text) {
  const t = String(text).trim();
  return t.startsWith('-----') ? createPrivateKey(t) : createPrivateKey({ key: Buffer.from(t, 'base64'), format: 'der', type: 'pkcs8' });
}

export function publicKeyOf(text) {
  const t = String(text).trim();
  return t.startsWith('-----') ? createPublicKey(t) : createPublicKey({ key: Buffer.from(t, 'base64'), format: 'der', type: 'spki' });
}

/** 待签名串：去掉 exclude 与空值，按键名排序，k=v 以 & 连接（与接入包 AlipayCrypto.signContent 同一算法）。 */
export function signContent(params, exclude = ['sign']) {
  return Object.keys(params)
    .filter((k) => !exclude.includes(k) && params[k] !== undefined && params[k] !== null && params[k] !== '')
    .sort()
    .map((k) => `${k}=${params[k]}`)
    .join('&');
}

export function rsa2Sign(key, content) {
  return sign('sha256', Buffer.from(content, 'utf8'), key).toString('base64');
}

export function rsa2Verify(key, content, signature) {
  try {
    return verify('sha256', Buffer.from(content, 'utf8'), key, Buffer.from(String(signature ?? ''), 'base64'));
  } catch {
    return false;
  }
}

export function parseForm(text) {
  const out = {};
  for (const [k, v] of new URLSearchParams(text)) if (!(k in out)) out[k] = v;
  return out;
}

const BEIJING_MS = 8 * 3600 * 1000;
/** 北京时间 yyyy-MM-dd HH:mm:ss。 */
export function beijing(ms) {
  return new Date(ms + BEIJING_MS).toISOString().slice(0, 19).replace('T', ' ');
}

function parseBeijing(text) {
  const m = /^(\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})$/.exec(String(text ?? ''));
  return m ? Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]) - BEIJING_MS : null;
}

// ---------------------------------------------------------------- GBK 编码（账单 CSV 与 zip 文件名）

let gbkTable;
/** 用运行时的 GBK 解码表反推编码表（Node 自带 ICU 只能解码 GBK）。表外字符写成 ?。 */
export function encodeGbk(text) {
  if (!gbkTable) {
    gbkTable = new Map();
    const dec = new TextDecoder('gbk');
    for (let lead = 0x81; lead <= 0xfe; lead++) {
      for (let trail = 0x40; trail <= 0xfe; trail++) {
        if (trail === 0x7f) continue;
        const ch = dec.decode(Buffer.from([lead, trail]));
        if (ch.length === 1 && ch !== '�' && !gbkTable.has(ch)) gbkTable.set(ch, [lead, trail]);
      }
    }
  }
  const out = [];
  for (const ch of text) {
    const c = ch.codePointAt(0);
    if (c < 0x80) out.push(c);
    else out.push(...(gbkTable.get(ch) ?? [0x3f]));
  }
  return Buffer.from(out);
}

/** 最小 zip（deflate）：entries = [{name: Buffer, data: Buffer}]；文件名按原样字节写入（不置 UTF-8 标志，接入包按 GBK 读）。 */
export function zip(entries) {
  const locals = [];
  const centrals = [];
  let offset = 0;
  for (const e of entries) {
    const deflated = zlib.deflateRawSync(e.data);
    const crc = zlib.crc32(e.data) >>> 0;
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0, 6);
    local.writeUInt16LE(8, 8);
    local.writeUInt32LE(0, 10);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(deflated.length, 18);
    local.writeUInt32LE(e.data.length, 22);
    local.writeUInt16LE(e.name.length, 26);
    local.writeUInt16LE(0, 28);
    locals.push(local, e.name, deflated);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(0, 8);
    central.writeUInt16LE(8, 10);
    central.writeUInt32LE(0, 12);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(deflated.length, 20);
    central.writeUInt32LE(e.data.length, 24);
    central.writeUInt16LE(e.name.length, 28);
    central.writeUInt32LE(offset, 42);
    centrals.push(central, e.name);
    offset += 30 + e.name.length + deflated.length;
  }
  const cd = Buffer.concat(centrals);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(entries.length, 8);
  end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(cd.length, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, cd, end]);
}

const yuan = (fen) => (fen / 100).toFixed(2);
const fenOf = (text) => (/^\d+(\.\d{1,2})?$/.test(String(text ?? '')) ? Math.round(Number(text) * 100) : NaN);
const FEE_RATE = 0.006;
const BILL_HEADER = ['支付宝交易号', '商户订单号', '业务类型', '商品名称', '创建时间', '完成时间', '门店编号', '门店名称', '操作员', '终端号', '对方账户',
  '订单金额（元）', '商家实收（元）', '支付宝红包（元）', '集分宝（元）', '支付宝优惠（元）', '商家优惠（元）', '券核销金额（元）', '券名称',
  '商家红包消费金额（元）', '卡消费金额（元）', '退款批次号/请求号', '服务费（元）', '分润（元）', '备注'];

export function createMockServer(options = {}) {
  const env = process.env;
  const log = options.log ?? ((line) => console.log(line));
  const now = options.now ?? (() => Date.now());
  const appId = options.appId ?? env.ALIPAY_MOCK_APP_ID ?? '';
  const sellerId = options.sellerId ?? env.ALIPAY_MOCK_SELLER_ID ?? '2088000000000001';
  const appKeyText = options.appPublicKey ?? env.ALIPAY_MOCK_APP_PUBLIC_KEY ?? '';
  const appKey = appKeyText ? publicKeyOf(appKeyText) : null;
  const alipayText = options.privateKey ?? env.ALIPAY_MOCK_PRIVATE_KEY ?? '';
  let alipayKey;
  if (alipayText) {
    alipayKey = privateKeyOf(alipayText);
  } else {
    alipayKey = generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey;
    log('ALIPAY_MOCK_PRIVATE_KEY not set: generated a temporary key pair');
  }
  const alipayPublicPem = createPublicKey(alipayKey).export({ type: 'spki', format: 'pem' });

  const fresh = () => ({ trades: new Map(), notifications: [], faults: new Map(), bills: new Map(), seq: 0 });
  let state = fresh();

  const nextId = (prefix) => {
    state.seq += 1;
    return `${prefix}${beijing(now()).replace(/\D/g, '').slice(0, 8)}${String(now()).slice(-8)}${String(state.seq).padStart(6, '0')}`;
  };

  function respond(method, body) {
    const node = `${method.replace(/\./g, '_')}_response`;
    const raw = JSON.stringify(body);
    return `{"${node}":${raw},"sign":"${rsa2Sign(alipayKey, raw)}"}`;
  }

  const ok = (fields) => ({ code: '10000', msg: 'Success', ...fields });
  const biz = (subCode, subMsg) => ({ code: '40004', msg: 'Business Failed', sub_code: subCode, sub_msg: subMsg });

  function fault(method) {
    const f = state.faults.get(method);
    if (!f || f.count === 0) return null;
    if (f.count > 0) f.count -= 1;
    return { code: f.code, msg: 'mock fault', sub_code: f.subCode, sub_msg: 'mock fault' };
  }

  /** 公共参数与签名校验；不通过返回错误节点。 */
  function check(p) {
    if (!p.method || !p.sign || p.sign_type !== 'RSA2' || !p.biz_content) {
      return { code: '40001', msg: 'Missing Required Arguments', sub_code: 'isv.missing-signature', sub_msg: '缺少签名参数' };
    }
    if (appId && p.app_id !== appId) return { code: '40002', msg: 'Invalid Arguments', sub_code: 'isv.invalid-app-id', sub_msg: '无效的 AppID 参数' };
    if (appKey && !rsa2Verify(appKey, signContent(p, ['sign']), p.sign)) {
      return { code: '40002', msg: 'Invalid Arguments', sub_code: 'isv.invalid-signature', sub_msg: '验签出错' };
    }
    return null;
  }

  function trade(t) {
    const out = { out_trade_no: t.outTradeNo, trade_no: t.tradeNo, trade_status: t.status, total_amount: yuan(t.total), buyer_pay_amount: t.paidAt ? yuan(t.total) : '0.00' };
    if (t.paidAt) Object.assign(out, { buyer_open_id: t.buyerOpenId, send_pay_date: beijing(t.paidAt), receipt_amount: yuan(t.total) });
    return out;
  }

  async function notify(t, extra = {}) {
    const p = {
      notify_time: beijing(now()), notify_type: 'trade_status_sync', notify_id: randomBytes(16).toString('hex'), app_id: t.appId, charset: 'utf-8',
      version: '1.0', sign_type: 'RSA2', trade_no: t.tradeNo, out_trade_no: t.outTradeNo, buyer_open_id: t.buyerOpenId, seller_id: sellerId,
      trade_status: t.status, total_amount: yuan(t.total), receipt_amount: yuan(t.total), buyer_pay_amount: yuan(t.total),
      subject: t.subject, gmt_create: beijing(t.createdAt), gmt_payment: t.paidAt ? beijing(t.paidAt) : undefined, ...extra,
    };
    for (const k of Object.keys(p)) if (p[k] === undefined) delete p[k];
    p.sign = rsa2Sign(alipayKey, signContent(p, ['sign', 'sign_type']));
    const record = { at: new Date(now()).toISOString(), outTradeNo: t.outTradeNo, tradeStatus: t.status, refund: extra.out_biz_no ?? null };
    if (!t.notifyUrl) {
      record.delivered = false;
      record.error = 'no notify_url';
    } else {
      try {
        const res = await fetch(t.notifyUrl, {
          method: 'POST',
          headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=utf-8' },
          body: new URLSearchParams(p).toString(),
          signal: AbortSignal.timeout(5000),
        });
        record.statusCode = res.status;
        record.response = (await res.text()).slice(0, 100);
        record.delivered = res.ok && record.response.trim() === 'success';
      } catch (e) {
        record.delivered = false;
        record.error = String(e?.message ?? e);
      }
    }
    state.notifications.unshift(record);
    state.notifications.length = Math.min(state.notifications.length, 100);
    log(`notify ${t.outTradeNo} ${t.status}${record.refund ? ' refund ' + record.refund : ''} -> ${record.statusCode ?? record.error}`);
    return record;
  }

  async function pay(outTradeNo, sendNotify, buyerOpenId) {
    const t = state.trades.get(outTradeNo);
    if (!t) throw Object.assign(new Error('交易不存在：买家还没打开支付页'), { status: 404 });
    if (t.status !== 'WAIT_BUYER_PAY') throw Object.assign(new Error(`交易状态为 ${t.status}`), { status: 409 });
    if (t.expireAt && now() > t.expireAt) throw Object.assign(new Error('交易已过期（time_expire）'), { status: 409 });
    t.status = 'TRADE_SUCCESS';
    t.paidAt = now();
    t.buyerOpenId = buyerOpenId || t.buyerOpenId;
    const notification = sendNotify ? await notify(t) : { delivered: false, reason: 'notify=false' };
    return { trade: trade(t), notification };
  }

  function openPage(p) {
    const err = check(p);
    if (err) return { error: `${err.sub_code}：${err.sub_msg}` };
    let b;
    try {
      b = JSON.parse(p.biz_content);
    } catch {
      return { error: 'biz_content 不是 JSON' };
    }
    const total = fenOf(b.total_amount);
    if (!b.out_trade_no || !/^[A-Za-z0-9_-]{1,64}$/.test(b.out_trade_no) || !(total > 0) || !b.subject) {
      return { error: 'out_trade_no、total_amount、subject 必填且格式正确' };
    }
    const expected = p.method === 'alipay.trade.wap.pay' ? 'QUICK_WAP_WAY' : 'FAST_INSTANT_TRADE_PAY';
    if (b.product_code !== expected) return { error: `product_code 应为 ${expected}` };
    const expireAt = b.time_expire ? parseBeijing(b.time_expire) : null;
    if (expireAt && now() > expireAt) return { error: '交易已过期（time_expire），请回商户重新发起支付' };
    let t = state.trades.get(b.out_trade_no);
    if (t) {
      if (t.total !== total) return { error: '交易信息被篡改（同一商户订单号金额不同）' };
      if (t.status !== 'WAIT_BUYER_PAY') return { error: `交易状态为 ${t.status}，不能再付款` };
      t.expireAt = expireAt;
      t.returnUrl = p.return_url || t.returnUrl;
      t.notifyUrl = p.notify_url || t.notifyUrl;
    } else {
      t = {
        appId: p.app_id, outTradeNo: b.out_trade_no, tradeNo: nextId(''), subject: b.subject, total, status: 'WAIT_BUYER_PAY',
        createdAt: now(), expireAt, notifyUrl: p.notify_url, returnUrl: p.return_url, buyerOpenId: `074mock${randomBytes(8).toString('hex')}`,
        channel: p.method === 'alipay.trade.wap.pay' ? 'WAP' : 'PAGE', refunds: new Map(),
      };
      state.trades.set(t.outTradeNo, t);
    }
    return { trade: t };
  }

  function returnTarget(t) {
    if (!t.returnUrl) return null;
    const q = { app_id: t.appId, method: 'alipay.trade.page.pay.return', charset: 'utf-8', sign_type: 'RSA2', timestamp: beijing(now()), version: '1.0',
      out_trade_no: t.outTradeNo, trade_no: t.tradeNo, total_amount: yuan(t.total), seller_id: sellerId };
    q.sign = rsa2Sign(alipayKey, signContent(q, ['sign', 'sign_type']));
    return t.returnUrl + (t.returnUrl.includes('?') ? '&' : '?') + new URLSearchParams(q).toString();
  }

  const esc = (s) => String(s).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

  function payPageHtml(t) {
    return `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>支付宝模拟收银台</title>
<h1>支付宝模拟收银台</h1><p>${esc(t.subject)}</p><p>商户订单号 ${esc(t.outTradeNo)}</p><p style="font-size:2em">¥${yuan(t.total)}</p>
<form method="post" action="/_mock/trades/${encodeURIComponent(t.outTradeNo)}/pay?redirect=1"><button style="font-size:1.4em">确认付款</button></form>
<p><small>这是本地模拟服务，不会真实扣款。</small></p>`;
  }

  function query(b) {
    const t = state.trades.get(b.out_trade_no ?? '') ?? [...state.trades.values()].find((x) => x.tradeNo === b.trade_no);
    return t ? ok(trade(t)) : biz('ACQ.TRADE_NOT_EXIST', '交易不存在');
  }

  function close(b) {
    const t = state.trades.get(b.out_trade_no ?? '');
    if (!t) return biz('ACQ.TRADE_NOT_EXIST', '交易不存在');
    if (t.status !== 'WAIT_BUYER_PAY') return biz('ACQ.TRADE_STATUS_ERROR', '交易状态不合法');
    t.status = 'TRADE_CLOSED';
    return ok({ out_trade_no: t.outTradeNo, trade_no: t.tradeNo });
  }

  async function refund(b) {
    const t = state.trades.get(b.out_trade_no ?? '');
    if (!t) return biz('ACQ.TRADE_NOT_EXIST', '交易不存在');
    const amount = fenOf(b.refund_amount);
    if (!(amount > 0)) return { code: '40002', msg: 'Invalid Arguments', sub_code: 'isv.invalid-parameter', sub_msg: 'refund_amount 格式不对' };
    const reqNo = b.out_request_no || t.outTradeNo;
    const refunded = [...t.refunds.values()].reduce((s, r) => s + r.amount, 0);
    const existing = t.refunds.get(reqNo);
    if (existing) {
      return ok({ out_trade_no: t.outTradeNo, trade_no: t.tradeNo, buyer_logon_id: '159****0000', fund_change: 'N', refund_fee: yuan(refunded), send_back_fee: '0.00' });
    }
    if (t.status === 'WAIT_BUYER_PAY') return biz('ACQ.TRADE_STATUS_ERROR', '交易状态不合法');
    if (t.status === 'TRADE_FINISHED') return biz('ACQ.TRADE_HAS_FINISHED', '交易已完结');
    if (t.status === 'TRADE_CLOSED' && refunded === 0) return biz('ACQ.TRADE_STATUS_ERROR', '交易状态不合法');
    if (refunded + amount > t.total) return biz('ACQ.REFUND_AMT_NOT_EQUAL_TOTAL', '退款金额超限');
    t.refunds.set(reqNo, { outRequestNo: reqNo, amount, reason: b.refund_reason ?? '', at: now() });
    if (refunded + amount === t.total) t.status = 'TRADE_CLOSED';
    const total = refunded + amount;
    // 官方在退款后另发一条交易状态同步通知（带 out_biz_no、refund_fee、gmt_refund），不阻塞同步应答
    setImmediate(() => notify(t, { out_biz_no: reqNo, refund_fee: yuan(total), gmt_refund: beijing(now()) }).catch(() => {}));
    return ok({ out_trade_no: t.outTradeNo, trade_no: t.tradeNo, buyer_logon_id: '159****0000', fund_change: 'Y', refund_fee: yuan(total),
      gmt_refund_pay: beijing(now()), send_back_fee: yuan(amount) });
  }

  function refundQuery(b) {
    const t = state.trades.get(b.out_trade_no ?? '');
    if (!t) return biz('ACQ.TRADE_NOT_EXIST', '交易不存在');
    const r = t.refunds.get(b.out_request_no ?? '');
    if (!r) return ok({ out_trade_no: t.outTradeNo, trade_no: t.tradeNo });
    return ok({ out_trade_no: t.outTradeNo, trade_no: t.tradeNo, out_request_no: r.outRequestNo, total_amount: yuan(t.total),
      refund_amount: yuan(r.amount), refund_status: 'REFUND_SUCCESS', gmt_refund_pay: beijing(r.at) });
  }

  function billRows(date) {
    const rows = [];
    for (const t of state.trades.values()) {
      if (t.paidAt && beijing(t.paidAt).startsWith(date)) {
        rows.push([t.tradeNo, t.outTradeNo, '交易', t.subject, beijing(t.createdAt), beijing(t.paidAt), '', '', '', '', '159****0000',
          yuan(t.total), yuan(t.total), '0.00', '0.00', '0.00', '0.00', '0.00', '', '0.00', '0.00', '', (-Math.round(t.total * FEE_RATE) / 100).toFixed(2), '0.00', '']);
      }
      for (const r of t.refunds.values()) {
        if (beijing(r.at).startsWith(date)) {
          rows.push([t.tradeNo, t.outTradeNo, '退款', t.subject, beijing(t.createdAt), beijing(r.at), '', '', '', '', '159****0000',
            yuan(t.total), (-r.amount / 100).toFixed(2), '0.00', '0.00', '0.00', '0.00', '0.00', '', '0.00', '0.00', r.outRequestNo,
            (Math.round(r.amount * FEE_RATE) / 100).toFixed(2), '0.00', r.reason]);
        }
      }
    }
    return rows;
  }

  function billCsv(date, rows) {
    const d = date.replace(/-/g, '');
    const next = beijing(Date.UTC(+date.slice(0, 4), +date.slice(5, 7) - 1, +date.slice(8, 10)) - BEIJING_MS + 86400000).slice(0, 10);
    const sum = (type, i) => rows.filter((r) => r[2] === type).reduce((s, r) => s + Number(r[i]), 0).toFixed(2);
    const trades = rows.filter((r) => r[2] === '交易').length;
    const refunds = rows.filter((r) => r[2] === '退款').length;
    return [
      '#支付宝业务明细查询',
      `#账号：[${sellerId}0156]`,
      `#起始日期：[${date.slice(0, 4)}年${date.slice(5, 7)}月${date.slice(8, 10)}日 00:00:00]   终止日期：[${next.slice(0, 4)}年${next.slice(5, 7)}月${next.slice(8, 10)}日 00:00:00]`,
      '#-----------------------------------------业务明细列表----------------------------------------',
      BILL_HEADER.join(','),
      ...rows.map((r) => r.map((f) => `${f}\t`).join(',')),
      '#-----------------------------------------业务明细列表结束------------------------------------',
      `#交易合计：${trades}笔，商家实收共${sum('交易', 12)}元，商家优惠共0.00元`,
      `#退款合计：${refunds}笔，商家实收退款共${sum('退款', 12)}元，商家优惠退款共0.00元`,
      `#导出时间：[${d.slice(0, 4)}年${d.slice(4, 6)}月${d.slice(6, 8)}日 23:59:59]`,
      '',
    ].join('\r\n');
  }

  function billQuery(b, host) {
    if (b.bill_type !== 'trade') return biz('isp.bill_type_not_support', '暂不支持该账单类型');
    if (!/^\d{4}-\d{2}-\d{2}$/.test(b.bill_date ?? '')) return { code: '40002', msg: 'Invalid Arguments', sub_code: 'isv.invalid-parameter', sub_msg: 'bill_date 格式不对' };
    const rows = billRows(b.bill_date);
    if (rows.length === 0) return biz('isp.bill_not_exist', '账单不存在');
    const csv = billCsv(b.bill_date, rows);
    const prefix = `${sellerId}0156_${b.bill_date.replace(/-/g, '')}`;
    const summary = [`#支付宝业务汇总查询`, '门店编号,门店名称,交易订单总笔数,退款订单总笔数,订单金额（元）,商家实收（元）', '', ''].join('\r\n');
    const file = zip([
      { name: encodeGbk(`${prefix}_业务明细.csv`), data: encodeGbk(csv) },
      { name: encodeGbk(`${prefix}_业务明细(汇总).csv`), data: encodeGbk(summary) },
    ]);
    const token = randomBytes(12).toString('hex');
    state.bills.set(token, { file, csv });
    const base = options.publicUrl ?? env.ALIPAY_MOCK_PUBLIC_URL ?? `http://${host}`;
    return ok({ bill_download_url: `${base.replace(/\/$/, '')}/_bill/${token}.zip` });
  }

  async function readBody(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    return Buffer.concat(chunks).toString('utf8');
  }

  const API = {
    'alipay.trade.query': query,
    'alipay.trade.close': close,
    'alipay.trade.refund': refund,
    'alipay.trade.fastpay.refund.query': refundQuery,
    'alipay.data.dataservice.bill.downloadurl.query': billQuery,
  };

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    const path = url.pathname;
    const send = (status, body, type = 'application/json;charset=utf-8', headers = {}) => {
      const buf = Buffer.isBuffer(body) ? body : Buffer.from(typeof body === 'string' ? body : JSON.stringify(body));
      res.writeHead(status, { 'Content-Type': type, 'Content-Length': buf.length, ...headers });
      res.end(buf);
    };
    let m;
    try {
      const text = await readBody(req);
      if (path === '/gateway.do') {
        const p = { ...Object.fromEntries(url.searchParams), ...parseForm(text) };
        if (req.method === 'GET' && (p.method === 'alipay.trade.page.pay' || p.method === 'alipay.trade.wap.pay')) {
          const r = openPage(p);
          log(`GET ${p.method} ${r.trade?.outTradeNo ?? '-'} ${r.error ? 'ERROR' : 'OPEN'}`);
          return r.error ? send(400, `<!doctype html><meta charset="utf-8"><h1>支付失败</h1><p>${esc(r.error)}</p>`, 'text/html;charset=utf-8') : send(200, payPageHtml(r.trade), 'text/html;charset=utf-8');
        }
        const method = p.method ?? 'error';
        let body = check(p);
        let parsed;
        if (!body) {
          try {
            parsed = JSON.parse(p.biz_content);
          } catch {
            body = { code: '40002', msg: 'Invalid Arguments', sub_code: 'isv.invalid-parameter', sub_msg: 'biz_content 不是 JSON' };
          }
        }
        if (!body) body = fault(method);
        if (!body) {
          const fn = API[method];
          body = fn ? await fn(parsed, req.headers.host) : { code: '40004', msg: 'Business Failed', sub_code: 'isv.invalid-method', sub_msg: '不存在的方法名' };
        }
        log(`POST ${method} ${parsed?.out_trade_no ?? ''} ${body.code}${body.sub_code ? ' ' + body.sub_code : ''}`);
        return send(200, respond(method, body));
      }
      if (req.method === 'GET' && (m = path.match(/^\/_bill\/([0-9a-f]+)\.zip$/))) {
        const bill = state.bills.get(m[1]);
        return bill ? send(200, bill.file, 'application/zip') : send(404, { error: 'bill expired' });
      }
      // ---- 控制接口 ----
      if (req.method === 'GET' && path === '/_mock/health') return send(200, { status: 'ok' });
      if (req.method === 'GET' && path === '/_mock/trades') {
        return send(200, { trades: [...state.trades.values()].map((t) => ({ ...trade(t), refunds: [...t.refunds.values()].map((r) => ({ out_request_no: r.outRequestNo, refund_amount: yuan(r.amount) })) })) });
      }
      if (req.method === 'GET' && path === '/_mock/notifications') return send(200, { notifications: state.notifications });
      if (req.method === 'GET' && path === '/_mock/alipay-public-key') return send(200, alipayPublicPem, 'text/plain');
      if (req.method === 'GET' && path === '/_mock/bill-csv') {
        const date = url.searchParams.get('date') ?? beijing(now()).slice(0, 10);
        return send(200, billCsv(date, billRows(date)), 'text/plain;charset=utf-8');
      }
      if (req.method === 'GET' && path === '/_mock/pay') {
        const rows = [...state.trades.values()].filter((t) => t.status === 'WAIT_BUYER_PAY')
          .map((t) => `<tr><td>${esc(t.outTradeNo)}</td><td>¥${yuan(t.total)}</td><td><form method="post" action="/_mock/trades/${encodeURIComponent(t.outTradeNo)}/pay?redirect=1"><button>模拟付款</button></form></td></tr>`).join('');
        return send(200, `<!doctype html><meta charset="utf-8"><title>支付宝模拟服务</title><h1>待付款交易（买家已打开支付页）</h1><table border="1" cellpadding="6">${rows || '<tr><td>没有待付款交易</td></tr>'}</table>`, 'text/html;charset=utf-8');
      }
      if (req.method === 'POST' && path === '/_mock/reset') {
        state = fresh();
        return send(200, { reset: true });
      }
      if (req.method === 'POST' && path === '/_mock/fault') {
        const b = JSON.parse(text || '{}');
        if (!b.method) return send(400, { error: 'method 必填' });
        if (b.code) state.faults.set(b.method, { code: String(b.code), subCode: String(b.subCode ?? ''), count: Number.isInteger(b.count) ? b.count : -1 });
        else state.faults.delete(b.method);
        return send(200, { faults: Object.fromEntries(state.faults) });
      }
      if (req.method === 'POST' && (m = path.match(/^\/_mock\/trades\/([^/]+)\/pay$/))) {
        const r = await pay(decodeURIComponent(m[1]), url.searchParams.get('notify') !== 'false', url.searchParams.get('buyer_open_id'));
        if (url.searchParams.get('redirect') === '1') {
          const target = returnTarget(state.trades.get(decodeURIComponent(m[1])));
          return target ? send(302, '', 'text/plain', { Location: target }) : send(200, '<!doctype html><meta charset="utf-8"><h1>付款成功</h1>', 'text/html;charset=utf-8');
        }
        return send(200, r);
      }
      return send(404, { error: 'no route' });
    } catch (e) {
      log(`${req.method} ${path} ${e.status ?? 500} ${e.message}`);
      return send(e.status ?? 500, { error: e.message });
    }
  });
  return server;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const port = Number(process.env.PORT ?? 12123);
  createMockServer().listen(port, () => console.log(`alipay-mock listening on ${port}`));
}
