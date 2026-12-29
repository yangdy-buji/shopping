// 微信支付 APIv3（直连商户）本地模拟服务（中国站 C5-1c1，变更 cn-#50）：中国站 staging 与本机演练时，接入包 payment-wechatpay
// （连接 wechatpay-main 的 base-url 与 mp-base-url 填本服务地址）对接它，扫码下单 → 付款 → 回调 → 退款 → 对账才走得通。
// 只用 Node 22 标准库，状态在内存（重启清空）。只实现接入包用到的部分，报文与官方同形：
//   POST /v3/pay/transactions/native | jsapi | h5       下单（native 回 code_url，jsapi 要 payer.openid、回 prepay_id，h5 要 scene_info、回 h5_url）；同一商户单号同金额重复下单回原结果
//   GET  /v3/pay/transactions/out-trade-no/{no}?mchid=   查单（ORDER_NOT_EXIST 404）
//   POST /v3/pay/transactions/out-trade-no/{no}/close    关单 204（已支付 400 ORDERPAID）
//   POST /v3/refund/domestic/refunds                     申请退款（PROCESSING，WECHATPAY_MOCK_REFUND_DELAY_MS 后转 SUCCESS 并回调）；同一退款单号回原结果
//   GET  /v3/refund/domestic/refunds/{no}                查退款（RESOURCE_NOT_EXISTS 404）
//   GET  /v3/bill/tradebill?bill_date=&bill_type=ALL     交易账单元数据（当日无交易 400 NO_STATEMENT_EXIST），download_url 指向 /v3/billdownload/file
//   POST /cgi-bin/stable_token、/wxa/sec/order/upload_shipping_info、upload_combined_shipping_info   小程序接口调用凭证与发货信息录入
//   GET  /sns/jscode2session、/sns/oauth2/access_token  小程序 / App 登录换 openid（小程序审计 S5，cn-#59）：校验 appid 与 secret；
//        code 形如 mock-<名字> 时 openid 由名字决定（同名同一个人），其他 code（开发者工具里 wx.login 的随机值）一律给同一个 openid
//   POST /wxa/business/getuserphonenumber?access_token=  手机号快速验证组件的 code 换手机号：code 是 11 位大陆号码就用它，否则按 code 派生 139 号段
// 平台收付通（合单支付、分账、二级商户进件）在 ecommerce.mjs。
// 签名：设了 WECHATPAY_MOCK_MERCHANT_PUBLIC_KEY 时按官方算法验请求签名（Authorization: WECHATPAY2-SHA256-RSA2048，SHA256withRSA，
//   签名串 METHOD\nURL\nTIMESTAMP\nNONCE\nBODY\n），不对回 401 SIGN_ERROR；应答与回调用 WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY 签名
//   （Wechatpay-Timestamp / Nonce / Serial / Signature，序列号 WECHATPAY_MOCK_PUBLIC_KEY_ID）；回调 resource 用 WECHATPAY_MOCK_API_V3_KEY 做 AEAD_AES_256_GCM。
//   密钥可以是 PEM，也可以是不带头尾的单行 Base64（DER：私钥 PKCS#8、公钥 SubjectPublicKeyInfo）。没给平台私钥时启动临时生成一对（只适合单测）。
// 回调发到下单 / 退款请求里的 notify_url（官方要求 https；模拟服务也接受 http，便于容器内直连网关）。
// 控制接口（不是微信接口）：GET /_mock/health；GET /_mock/orders；GET /_mock/pay（待付款订单的付款页，给测试人员点）；
//   GET /_mock/h5?no=（h5_url 指向的付款页：付款后回到 redirect_url）；
//   POST /_mock/transactions/{no}/pay?openid=&notify=false  模拟买家付款（缺省发 TRANSACTION.SUCCESS 回调；notify=false 模拟回调丢失）；
//   POST /_mock/refunds/{no}/result?status=SUCCESS|ABNORMAL|CLOSED  立即给退款定结果并回调；GET /_mock/notifications；GET /_mock/shipping；
//   POST /_mock/fault {op: create|query|close|refund|bill|upload, status, code, count}；POST /_mock/reset。
// 日志只打印方法、路径、状态码与单号，不打印 openid 与密钥。

import http from 'node:http';
import { createCipheriv, createHash, createPrivateKey, createPublicKey, generateKeyPairSync, randomBytes, sign, verify } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { ecommerceRoutes, freshEcommerce } from './ecommerce.mjs';

export const AUTH_SCHEMA = 'WECHATPAY2-SHA256-RSA2048';

/** PEM 或单行 Base64 DER → KeyObject。 */
export function privateKeyOf(text) {
  const t = String(text).trim();
  return t.startsWith('-----') ? createPrivateKey(t) : createPrivateKey({ key: Buffer.from(t, 'base64'), format: 'der', type: 'pkcs8' });
}

export function publicKeyOf(text) {
  const t = String(text).trim();
  return t.startsWith('-----') ? createPublicKey(t) : createPublicKey({ key: Buffer.from(t, 'base64'), format: 'der', type: 'spki' });
}

export function rsaSign(key, message) {
  return sign('sha256', Buffer.from(message, 'utf8'), key).toString('base64');
}

export function rsaVerify(key, message, signature) {
  try {
    return verify('sha256', Buffer.from(message, 'utf8'), key, Buffer.from(signature, 'base64'));
  } catch {
    return false;
  }
}

/** 回调 resource 加密：AEAD_AES_256_GCM，密钥 APIv3 密钥（32 字节），nonce 12 字节字符串，密文末尾 16 字节为认证标签。 */
export function encryptResource(apiV3Key, associatedData, nonce, plaintext) {
  const c = createCipheriv('aes-256-gcm', Buffer.from(apiV3Key, 'utf8'), Buffer.from(nonce, 'utf8'), { authTagLength: 16 });
  if (associatedData) c.setAAD(Buffer.from(associatedData, 'utf8'));
  const out = Buffer.concat([c.update(plaintext, 'utf8'), c.final(), c.getAuthTag()]);
  return out.toString('base64');
}

/** 解析 Authorization 头的键值。 */
export function parseAuthorization(header) {
  const h = String(header ?? '');
  if (!h.startsWith(AUTH_SCHEMA + ' ')) return null;
  const out = {};
  for (const m of h.slice(AUTH_SCHEMA.length + 1).matchAll(/(\w+)="([^"]*)"/g)) out[m[1]] = m[2];
  return out;
}

/** RFC 3339 北京时间（yyyy-MM-ddTHH:mm:ss+08:00）。 */
export function rfc3339(ms) {
  const d = new Date(ms + 8 * 3600 * 1000);
  return d.toISOString().slice(0, 19) + '+08:00';
}

function beijing(ms) {
  return new Date(ms + 8 * 3600 * 1000).toISOString().slice(0, 19).replace('T', ' ');
}

const yuan = (fen) => (fen / 100).toFixed(2);
const nonceStr = () => randomBytes(16).toString('hex').toUpperCase();
const BILL_COLUMNS = ['交易时间', '公众账号ID', '商户号', '特约商户号', '设备号', '微信订单号', '商户订单号', '用户标识', '交易类型', '交易状态', '付款银行', '货币种类',
  '应结订单金额', '代金券金额', '微信退款单号', '商户退款单号', '退款金额', '充值券退款金额', '退款类型', '退款状态', '商品名称', '商户数据包', '手续费', '费率',
  '订单金额', '申请退款金额', '费率备注'];
const FEE_RATE = 0.006;

export function createMockServer(options = {}) {
  const env = process.env;
  const log = options.log ?? ((line) => console.log(line));
  const now = options.now ?? (() => Date.now());
  const mchid = options.mchid ?? env.WECHATPAY_MOCK_MCHID ?? '';
  const merchantKeyText = options.merchantPublicKey ?? env.WECHATPAY_MOCK_MERCHANT_PUBLIC_KEY ?? '';
  const merchantKey = merchantKeyText ? publicKeyOf(merchantKeyText) : null;
  let platformKey;
  const platformText = options.platformPrivateKey ?? env.WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY ?? '';
  if (platformText) {
    platformKey = privateKeyOf(platformText);
  } else {
    platformKey = generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey;
    log('WECHATPAY_MOCK_PLATFORM_PRIVATE_KEY not set: generated a temporary platform key pair');
  }
  const platformPublicPem = createPublicKey(platformKey).export({ type: 'spki', format: 'pem' });
  const serial = options.publicKeyId ?? env.WECHATPAY_MOCK_PUBLIC_KEY_ID ?? 'PUB_KEY_ID_MOCK';
  const apiV3Key = options.apiV3Key ?? env.WECHATPAY_MOCK_API_V3_KEY ?? '';
  const mpAppId = options.mpAppId ?? env.WECHATPAY_MOCK_MP_APP_ID ?? '';
  const mpSecret = options.mpAppSecret ?? env.WECHATPAY_MOCK_MP_APP_SECRET ?? '';
  const refundDelay = Number(options.refundDelayMs ?? env.WECHATPAY_MOCK_REFUND_DELAY_MS ?? 1000);
  const timers = new Set();

  const fresh = () => ({ orders: new Map(), refunds: new Map(), notifications: [], shipping: [], tokens: new Set(), faults: new Map(), seq: 0, bills: new Map(), ecommerce: freshEcommerce() });
  let state = fresh();

  class ApiError extends Error {
    constructor(status, code, message) {
      super(message);
      this.status = status;
      this.code = code;
    }
  }

  const later = (fn, ms) => {
    const t = setTimeout(() => {
      timers.delete(t);
      Promise.resolve(fn()).catch(() => {});
    }, ms);
    timers.add(t);
  };
  const ecommerce = ecommerceRoutes({
    ApiError,
    mchid,
    refundDelay,
    later,
    now,
    beijing,
    yuan,
    rfc3339,
    state: () => state,
    fault: (op) => fault(op),
    nextId: (p) => nextId(p),
    notify: (...a) => notify(...a),
  });

  function signedHeaders(body) {
    const ts = String(Math.floor(now() / 1000));
    const nonce = nonceStr();
    return {
      'Request-ID': `mock-${nonce.toLowerCase()}`,
      'Wechatpay-Timestamp': ts,
      'Wechatpay-Nonce': nonce,
      'Wechatpay-Serial': serial,
      'Wechatpay-Signature': rsaSign(platformKey, `${ts}\n${nonce}\n${body}\n`),
    };
  }

  function checkSignature(req, pathAndQuery, body) {
    const auth = parseAuthorization(req.headers.authorization);
    if (!auth || !auth.mchid || !auth.signature || !auth.timestamp || !auth.nonce_str || !auth.serial_no) {
      throw new ApiError(401, 'SIGN_ERROR', 'Authorization 头缺失或格式不对');
    }
    if (mchid && auth.mchid !== mchid) throw new ApiError(401, 'SIGN_ERROR', '商户号与签名不符');
    if (Math.abs(Math.floor(now() / 1000) - Number(auth.timestamp)) > 300) throw new ApiError(401, 'SIGN_ERROR', '签名时间戳过期');
    if (merchantKey) {
      const msg = `${req.method}\n${pathAndQuery}\n${auth.timestamp}\n${auth.nonce_str}\n${body}\n`;
      if (!rsaVerify(merchantKey, msg, auth.signature)) throw new ApiError(401, 'SIGN_ERROR', '签名错误');
    }
    return auth;
  }

  function fault(op) {
    const f = state.faults.get(op);
    if (!f || f.count === 0) return;
    if (f.count > 0) f.count -= 1;
    throw new ApiError(f.status, f.code, `mock fault ${f.code}`);
  }

  function nextId(prefix) {
    state.seq += 1;
    return `${prefix}${String(now()).slice(-10)}${String(state.seq).padStart(8, '0')}`;
  }

  function publicOrder(o) {
    const out = {
      appid: o.appid,
      mchid: o.mchid,
      out_trade_no: o.outTradeNo,
      trade_type: o.tradeType,
      trade_state: o.state,
      trade_state_desc: { NOTPAY: '未支付', SUCCESS: '支付成功', CLOSED: '已关闭', REFUND: '转入退款', PAYERROR: '支付失败' }[o.state] ?? o.state,
      amount: { total: o.total, currency: 'CNY' },
    };
    if (o.transactionId) {
      Object.assign(out, {
        transaction_id: o.transactionId,
        bank_type: 'OTHERS',
        success_time: rfc3339(o.paidAt),
        payer: { openid: o.openid },
      });
      out.amount = { total: o.total, payer_total: o.total, currency: 'CNY', payer_currency: 'CNY' };
    }
    return out;
  }

  function publicRefund(r) {
    const o = state.orders.get(r.outTradeNo);
    return {
      refund_id: r.refundId,
      out_refund_no: r.outRefundNo,
      transaction_id: o.transactionId,
      out_trade_no: r.outTradeNo,
      channel: 'ORIGINAL',
      user_received_account: '支付用户零钱',
      ...(r.successAt ? { success_time: rfc3339(r.successAt) } : {}),
      create_time: rfc3339(r.createdAt),
      status: r.status,
      funds_account: 'AVAILABLE',
      amount: { total: o.total, refund: r.refund, payer_total: o.total, payer_refund: r.refund, settlement_refund: r.refund, settlement_total: o.total, discount_refund: 0, currency: 'CNY' },
    };
  }

  async function notify(url, eventType, originalType, summary, plain) {
    const record = { eventType, url, at: new Date(now()).toISOString(), ref: plain.out_refund_no ?? plain.out_trade_no ?? plain.combine_out_trade_no };
    if (!url) {
      record.delivered = false;
      record.error = 'no notify_url';
    } else if (!apiV3Key || Buffer.byteLength(apiV3Key, 'utf8') !== 32) {
      record.delivered = false;
      record.error = 'WECHATPAY_MOCK_API_V3_KEY must be 32 bytes';
    } else {
      const nonce = randomBytes(6).toString('hex');
      const associated = originalType;
      const body = JSON.stringify({
        id: crypto.randomUUID(),
        create_time: rfc3339(now()),
        resource_type: 'encrypt-resource',
        event_type: eventType,
        summary,
        resource: {
          original_type: originalType,
          algorithm: 'AEAD_AES_256_GCM',
          ciphertext: encryptResource(apiV3Key, associated, nonce, JSON.stringify(plain)),
          associated_data: associated,
          nonce,
        },
      });
      try {
        const res = await fetch(url, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', ...signedHeaders(body) },
          body,
          signal: AbortSignal.timeout(5000),
        });
        record.statusCode = res.status;
        record.delivered = res.status === 200 || res.status === 204;
        record.response = (await res.text()).slice(0, 200);
      } catch (e) {
        record.delivered = false;
        record.error = String(e?.message ?? e);
      }
    }
    state.notifications.unshift(record);
    state.notifications.length = Math.min(state.notifications.length, 100);
    log(`notify ${eventType} ${record.ref} -> ${record.statusCode ?? record.error}`);
    return record;
  }

  async function pay(outTradeNo, openid, sendNotify) {
    const o = state.orders.get(outTradeNo);
    if (!o) throw new ApiError(404, 'ORDER_NOT_EXIST', '订单不存在');
    if (o.state !== 'NOTPAY') throw new ApiError(400, 'ORDERPAID', `订单状态为 ${o.state}`);
    o.state = 'SUCCESS';
    o.paidAt = now();
    o.transactionId = nextId('4200');
    o.openid = openid || o.openid || `oMock${createHash('sha1').update(outTradeNo).digest('hex').slice(0, 20)}`;
    const notification = sendNotify
      ? await notify(o.notifyUrl, 'TRANSACTION.SUCCESS', 'transaction', '支付成功', publicOrder(o))
      : { delivered: false, reason: 'notify=false' };
    return { order: publicOrder(o), notification };
  }

  async function settleRefund(r, status) {
    if (r.status !== 'PROCESSING') return { refund: publicRefund(r), notification: { delivered: false, reason: 'already final' } };
    r.status = status;
    if (status === 'SUCCESS') r.successAt = now();
    const o = state.orders.get(r.outTradeNo);
    const plain = {
      mchid: o.mchid,
      out_trade_no: o.outTradeNo,
      transaction_id: o.transactionId,
      out_refund_no: r.outRefundNo,
      refund_id: r.refundId,
      refund_status: status,
      ...(r.successAt ? { success_time: rfc3339(r.successAt) } : {}),
      user_received_account: '支付用户零钱',
      amount: { total: o.total, refund: r.refund, payer_total: o.total, payer_refund: r.refund },
    };
    const summary = { SUCCESS: '退款成功', ABNORMAL: '退款异常', CLOSED: '退款关闭' }[status];
    return { refund: publicRefund(r), notification: await notify(r.notifyUrl, `REFUND.${status}`, 'refund', summary, plain) };
  }

  /** 查单与账单里的 trade_type：H5 支付官方叫 MWEB。 */
  const tradeTypeOf = (kind) => (kind === 'h5' ? 'MWEB' : kind.toUpperCase());

  function createOrder(kind, body, host) {
    fault('create');
    const b = JSON.parse(body || '{}');
    for (const k of ['appid', 'mchid', 'description', 'out_trade_no', 'notify_url']) {
      if (!b[k]) throw new ApiError(400, 'PARAM_ERROR', `输入源“/body/${k}”映射到字段“${k}”必填性规则校验失败，此字段为必填项`);
    }
    if (mchid && b.mchid !== mchid) throw new ApiError(400, 'MCH_NOT_EXISTS', '商户号不存在');
    if (!/^[A-Za-z0-9_\-|*]{6,32}$/.test(b.out_trade_no)) throw new ApiError(400, 'PARAM_ERROR', 'out_trade_no 须为 6-32 位字母数字或 _-|*');
    const total = b.amount?.total;
    if (!Number.isInteger(total) || total < 1) throw new ApiError(400, 'PARAM_ERROR', 'amount.total 须为正整数（分）');
    if ((b.amount?.currency ?? 'CNY') !== 'CNY') throw new ApiError(400, 'PARAM_ERROR', 'amount.currency 只支持 CNY');
    if (kind === 'jsapi' && !b.payer?.openid) throw new ApiError(400, 'PARAM_ERROR', 'JSAPI 下单 payer.openid 必填');
    if (kind === 'h5' && !(b.scene_info?.payer_client_ip && ['Wap', 'iOS', 'Android'].includes(b.scene_info?.h5_info?.type))) {
      throw new ApiError(400, 'PARAM_ERROR', 'H5 下单 scene_info.payer_client_ip、scene_info.h5_info.type 必填');
    }
    const existing = state.orders.get(b.out_trade_no);
    if (existing) {
      if (existing.state === 'SUCCESS' || existing.state === 'REFUND') throw new ApiError(400, 'ORDERPAID', '该订单已支付');
      if (existing.state === 'CLOSED') throw new ApiError(400, 'ORDER_CLOSED', '订单已关闭');
      if (existing.total !== total || existing.tradeType !== tradeTypeOf(kind)) throw new ApiError(400, 'INVALID_REQUEST', '201 商户订单号重复');
      return existing.response;
    }
    const o = {
      appid: b.appid,
      mchid: b.mchid,
      outTradeNo: b.out_trade_no,
      description: b.description,
      notifyUrl: b.notify_url,
      tradeType: tradeTypeOf(kind),
      total,
      openid: b.payer?.openid ?? null,
      state: 'NOTPAY',
      createdAt: now(),
    };
    if (kind === 'native') o.response = { code_url: `weixin://wxpay/bizpayurl?pr=${o.outTradeNo}` };
    else if (kind === 'h5') o.response = { h5_url: `http://${host}/_mock/h5?no=${encodeURIComponent(o.outTradeNo)}` };
    else o.response = { prepay_id: `wx${nextId('')}` };
    state.orders.set(o.outTradeNo, o);
    return o.response;
  }

  function refund(body) {
    fault('refund');
    const b = JSON.parse(body || '{}');
    if (!b.out_refund_no || !(b.out_trade_no || b.transaction_id)) throw new ApiError(400, 'PARAM_ERROR', 'out_refund_no、out_trade_no 必填');
    const existing = state.refunds.get(b.out_refund_no);
    if (existing) return publicRefund(existing);
    const o = b.out_trade_no ? state.orders.get(b.out_trade_no) : [...state.orders.values()].find((x) => x.transactionId === b.transaction_id);
    if (!o) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '订单不存在');
    if (o.state !== 'SUCCESS' && o.state !== 'REFUND') throw new ApiError(400, 'INVALID_REQUEST', '订单未支付，不能退款');
    const amount = b.amount ?? {};
    if (amount.total !== o.total) throw new ApiError(400, 'PARAM_ERROR', '订单金额与原订单不符');
    const refunded = [...state.refunds.values()].filter((r) => r.outTradeNo === o.outTradeNo && r.status !== 'CLOSED' && r.status !== 'ABNORMAL').reduce((s, r) => s + r.refund, 0);
    if (!Number.isInteger(amount.refund) || amount.refund < 1) throw new ApiError(400, 'PARAM_ERROR', 'amount.refund 须为正整数（分）');
    if (refunded + amount.refund > o.total) throw new ApiError(400, 'INVALID_REQUEST', '退款金额超过订单可退金额');
    const r = {
      refundId: nextId('5030'),
      outRefundNo: b.out_refund_no,
      outTradeNo: o.outTradeNo,
      refund: amount.refund,
      reason: b.reason ?? '',
      notifyUrl: b.notify_url ?? o.notifyUrl,
      status: 'PROCESSING',
      createdAt: now(),
    };
    state.refunds.set(r.outRefundNo, r);
    o.state = 'REFUND';
    if (refundDelay >= 0) {
      const t = setTimeout(() => {
        timers.delete(t);
        settleRefund(r, 'SUCCESS').catch(() => {});
      }, refundDelay);
      timers.add(t);
    }
    return publicRefund(r);
  }

  function billRows(date) {
    const rows = [];
    for (const o of state.orders.values()) {
      if (o.paidAt && beijing(o.paidAt).startsWith(date)) {
        const fee = Math.round(o.total * FEE_RATE);
        rows.push([beijing(o.paidAt), o.appid, o.mchid, '0', '', o.transactionId, o.outTradeNo, o.openid, o.tradeType, 'SUCCESS', 'OTHERS', 'CNY',
          yuan(o.total), '0.00', '0', '0', '0.00', '0.00', '', '', o.description, '', yuan(fee), '0.60%', yuan(o.total), '0.00', '']);
      }
    }
    for (const r of state.refunds.values()) {
      if (r.status === 'SUCCESS' && beijing(r.successAt).startsWith(date)) {
        const o = state.orders.get(r.outTradeNo);
        const fee = -Math.round(r.refund * FEE_RATE);
        rows.push([beijing(r.successAt), o.appid, o.mchid, '0', '', o.transactionId, o.outTradeNo, o.openid, o.tradeType, 'REFUND', 'OTHERS', 'CNY',
          '0.00', '0.00', r.refundId, r.outRefundNo, yuan(r.refund), '0.00', 'ORIGINAL', 'SUCCESS', o.description, '', yuan(fee), '0.60%', '0.00', yuan(r.refund), '']);
      }
    }
    return [...rows, ...ecommerce.billRows(date)];
  }

  function billCsv(rows) {
    const line = (fields) => fields.map((f) => '`' + f).join(',');
    const sum = (i) => rows.reduce((s, r) => s + Number(r[i]), 0).toFixed(2);
    return [
      BILL_COLUMNS.join(','),
      ...rows.map(line),
      '总交易单数,应结订单总金额,退款总金额,充值券退款总金额,手续费总金额,订单总金额,申请退款总金额',
      line([String(rows.length), sum(12), sum(16), '0.00', sum(22), sum(24), sum(25)]),
      '',
    ].join('\r\n');
  }

  function tradeBill(url, host) {
    fault('bill');
    const date = url.searchParams.get('bill_date') ?? '';
    if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) throw new ApiError(400, 'PARAM_ERROR', 'bill_date 格式 yyyy-MM-dd');
    const rows = billRows(date);
    if (rows.length === 0) throw new ApiError(400, 'NO_STATEMENT_EXIST', '账单不存在');
    const csv = billCsv(rows);
    const token = randomBytes(12).toString('hex');
    state.bills.set(token, csv);
    return {
      hash_type: 'SHA1',
      hash_value: createHash('sha1').update(Buffer.from(csv, 'utf8')).digest('hex'),
      download_url: `http://${host}/v3/billdownload/file?token=${token}`,
    };
  }

  /** 登录换 openid：与官方一样出错时 HTTP 200、正文带 errcode；jscode2session 的 Content-Type 是 text/plain。 */
  function login(url) {
    const q = url.searchParams;
    if (q.get('grant_type') !== 'authorization_code') return { errcode: 40002, errmsg: 'invalid grant_type' };
    if (mpAppId && q.get('appid') !== mpAppId) return { errcode: 40013, errmsg: 'invalid appid' };
    if (mpSecret && q.get('secret') !== mpSecret) return { errcode: 40125, errmsg: 'invalid appsecret' };
    const code = q.get('js_code') ?? q.get('code') ?? '';
    if (!code) return { errcode: 40029, errmsg: 'invalid code' };
    const name = code.startsWith('mock-') ? code.slice(5) : 'devtools';
    const openid = `oMOCK${createHash('sha256').update(`openid:${name}`).digest('hex').slice(0, 23)}`;
    return { openid, session_key: randomBytes(16).toString('base64') };
  }

  function mp(path, url, body) {
    if (path === '/cgi-bin/stable_token') {
      const b = JSON.parse(body || '{}');
      if (b.grant_type !== 'client_credential') return { errcode: 40002, errmsg: 'invalid grant_type' };
      if (mpAppId && b.appid !== mpAppId) return { errcode: 40013, errmsg: 'invalid appid' };
      if (mpSecret && b.secret !== mpSecret) return { errcode: 40125, errmsg: 'invalid appsecret' };
      const token = `MOCKTOKEN${randomBytes(12).toString('hex')}`;
      state.tokens.add(token);
      return { access_token: token, expires_in: 7200 };
    }
    if (path === '/wxa/business/getuserphonenumber') {
      if (!state.tokens.has(url.searchParams.get('access_token') ?? '')) return { errcode: 40001, errmsg: 'invalid credential, access_token is invalid or not latest' };
      const code = String(JSON.parse(body || '{}').code ?? '');
      if (!code) return { errcode: 40029, errmsg: 'invalid code' };
      const phone = /^1\d{10}$/.test(code) ? code : `139${String(parseInt(createHash('sha256').update(code).digest('hex').slice(0, 12), 16) % 100000000).padStart(8, '0')}`;
      return { errcode: 0, errmsg: 'ok', phone_info: { phoneNumber: phone, purePhoneNumber: phone, countryCode: '86', watermark: { appid: mpAppId, timestamp: Math.floor(now() / 1000) } } };
    }
    // upload_shipping_info、upload_combined_shipping_info（合单：每笔子单一段）
    if (!state.tokens.has(url.searchParams.get('access_token') ?? '')) return { errcode: 40001, errmsg: 'invalid credential, access_token is invalid or not latest' };
    const f = state.faults.get('upload');
    if (f && f.count !== 0) {
      if (f.count > 0) f.count -= 1;
      return { errcode: Number(f.code), errmsg: 'mock fault' };
    }
    const b = JSON.parse(body || '{}');
    const view = (o) => ({ order_key: o.order_key, logistics_type: o.logistics_type, delivery_mode: o.delivery_mode, shipping_list: (o.shipping_list ?? []).map((s) => ({ tracking_no: s.tracking_no, express_company: s.express_company })) });
    const combined = path.endsWith('upload_combined_shipping_info');
    if (combined && !b.sub_orders?.length) return { errcode: 268485216, errmsg: 'sub_orders missing' };
    state.shipping.unshift({ at: new Date(now()).toISOString(), ...(combined ? { order_key: b.order_key, sub_orders: b.sub_orders.map(view) } : view(b)) });
    return { errcode: 0, errmsg: 'ok' };
  }

  function payPage() {
    const pending = [...[...state.orders.values()].filter((o) => o.state === 'NOTPAY'), ...ecommerce.pending()];
    const rows = pending
      .map((o) => `<tr><td>${o.outTradeNo}</td><td>¥${yuan(o.total)}</td><td>${o.tradeType}</td><td><button onclick="pay('${o.outTradeNo}')">模拟付款</button></td></tr>`)
      .join('');
    return `<!doctype html><meta charset="utf-8"><title>微信支付模拟服务</title><h1>待付款订单</h1>
<table border="1" cellpadding="6"><tr><th>商户订单号</th><th>金额</th><th>方式</th><th></th></tr>${rows || '<tr><td colspan="4">没有待付款订单</td></tr>'}</table>
<script>async function pay(no){const r=await fetch('/_mock/transactions/'+no+'/pay',{method:'POST'});alert(r.ok?'已付款，回调已发出':'失败 '+r.status);location.reload();}</script>`;
  }

  /** h5_url 指向的付款页：真实微信在这里拉起微信 App，模拟服务给一个付款按钮；付款或取消后回到下单方追加的 redirect_url（只认 http / https）。 */
  function h5Page(url) {
    const no = url.searchParams.get('no') ?? '';
    const o = state.orders.get(no) ?? ecommerce.pending().find((c) => c.outTradeNo === no);
    if (!o || o.tradeType !== 'MWEB') throw new ApiError(404, 'ORDER_NOT_EXIST', '订单不存在');
    const raw = url.searchParams.get('redirect_url') ?? '';
    const back = /^https?:\/\//i.test(raw) ? raw : '';
    const js = (v) => JSON.stringify(v).replace(/</g, '\\u003c');
    return `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>微信支付模拟服务</title>
<h1>微信支付（模拟）</h1><p>商户订单号 ${o.outTradeNo}，金额 ¥${yuan(o.total)}</p>
<button onclick="pay()">模拟付款</button> <button onclick="done()">取消</button>
<script>const back=${js(back)};function done(){if(back)location.href=back;}
async function pay(){await fetch(${js(`/_mock/transactions/${o.outTradeNo}/pay`)},{method:'POST'});done();}</script>`;
  }

  async function readBody(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    return Buffer.concat(chunks).toString('utf8');
  }

  async function route(req, url, body) {
    const path = url.pathname;
    const pathAndQuery = path + url.search;
    let m;
    // ---- 控制接口 ----
    if (path.startsWith('/_mock/')) {
      if (req.method === 'GET' && path === '/_mock/health') return [200, { status: 'ok' }];
      if (req.method === 'GET' && path === '/_mock/orders') return [200, { orders: [...state.orders.values()].map(publicOrder), refunds: [...state.refunds.values()].map(publicRefund) }];
      if (req.method === 'GET' && path === '/_mock/pay') return [200, payPage(), 'text/html;charset=utf-8'];
      if (req.method === 'GET' && path === '/_mock/h5') return [200, h5Page(url), 'text/html;charset=utf-8'];
      if (req.method === 'GET' && path === '/_mock/notifications') return [200, { notifications: state.notifications }];
      if (req.method === 'GET' && path === '/_mock/shipping') return [200, { uploads: state.shipping }];
      if (req.method === 'GET' && path === '/_mock/platform-public-key') return [200, platformPublicPem, 'text/plain'];
      if (req.method === 'POST' && path === '/_mock/reset') {
        state = fresh();
        return [200, { reset: true }];
      }
      if (req.method === 'POST' && path === '/_mock/fault') {
        const b = JSON.parse(body || '{}');
        if (!b.op) throw new ApiError(400, 'PARAM_ERROR', 'op 必填');
        if (b.code) state.faults.set(b.op, { status: Number(b.status ?? 400), code: String(b.code), count: Number.isInteger(b.count) ? b.count : -1 });
        else state.faults.delete(b.op);
        return [200, { faults: Object.fromEntries(state.faults) }];
      }
      if (req.method === 'POST' && (m = path.match(/^\/_mock\/transactions\/([^/]+)\/pay$/))) {
        const payOne = state.ecommerce.combines.has(decodeURIComponent(m[1])) ? ecommerce.pay : pay;
        return [200, await payOne(decodeURIComponent(m[1]), url.searchParams.get('openid'), url.searchParams.get('notify') !== 'false')];
      }
      if (req.method === 'POST' && (m = path.match(/^\/_mock\/refunds\/([^/]+)\/result$/))) {
        const r = state.refunds.get(decodeURIComponent(m[1]));
        if (!r) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '退款单不存在');
        const status = url.searchParams.get('status') || 'SUCCESS';
        if (!['SUCCESS', 'ABNORMAL', 'CLOSED'].includes(status)) throw new ApiError(400, 'PARAM_ERROR', 'status 须为 SUCCESS / ABNORMAL / CLOSED');
        return [200, await settleRefund(r, status)];
      }
      const c = await ecommerce.control(req, url);
      if (c) return c;
      throw new ApiError(404, 'NOT_FOUND', 'no route');
    }
    // ---- 小程序服务端接口（access_token 鉴权，不走商户签名） ----
    if (req.method === 'GET' && (path === '/sns/jscode2session' || path === '/sns/oauth2/access_token')) {
      return [200, login(url), 'text/plain', true];
    }
    if (req.method === 'POST' && (path === '/cgi-bin/stable_token' || path === '/wxa/sec/order/upload_shipping_info' || path === '/wxa/sec/order/upload_combined_shipping_info' || path === '/wxa/business/getuserphonenumber')) {
      return [200, mp(path, url, body), null, true];
    }
    // ---- 微信支付 APIv3 ----
    if (!path.startsWith('/v3/')) throw new ApiError(404, 'NOT_FOUND', 'no route');
    // 图片上传只签 meta
    checkSignature(req, pathAndQuery, path === '/v3/merchant/media/upload' ? (body.split('\r\n\r\n')[1] ?? '').split('\r\n--')[0] : body);
    const e = ecommerce.api(req, url, body);
    if (e) return e;
    if (req.method === 'POST' && (m = path.match(/^\/v3\/pay\/transactions\/(native|jsapi|h5)$/))) return [200, createOrder(m[1], body, req.headers.host)];
    if (req.method === 'POST' && (m = path.match(/^\/v3\/pay\/transactions\/out-trade-no\/([^/]+)\/close$/))) {
      fault('close');
      const o = state.orders.get(decodeURIComponent(m[1]));
      if (!o) throw new ApiError(404, 'ORDER_NOT_EXIST', '订单不存在');
      if (o.state === 'SUCCESS' || o.state === 'REFUND') throw new ApiError(400, 'ORDERPAID', '订单已支付，不能关单');
      o.state = 'CLOSED';
      return [204, ''];
    }
    if (req.method === 'GET' && (m = path.match(/^\/v3\/pay\/transactions\/out-trade-no\/([^/]+)$/))) {
      fault('query');
      if (mchid && url.searchParams.get('mchid') !== mchid) throw new ApiError(400, 'PARAM_ERROR', 'mchid 与商户号不符');
      const o = state.orders.get(decodeURIComponent(m[1]));
      if (!o) throw new ApiError(404, 'ORDER_NOT_EXIST', '订单不存在');
      return [200, publicOrder(o)];
    }
    if (req.method === 'POST' && path === '/v3/refund/domestic/refunds') return [200, refund(body)];
    if (req.method === 'GET' && (m = path.match(/^\/v3\/refund\/domestic\/refunds\/([^/]+)$/))) {
      const r = state.refunds.get(decodeURIComponent(m[1]));
      if (!r) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '退款单不存在');
      return [200, publicRefund(r)];
    }
    if (req.method === 'GET' && path === '/v3/bill/tradebill') return [200, tradeBill(url, req.headers.host)];
    if (req.method === 'GET' && path === '/v3/billdownload/file') {
      const csv = state.bills.get(url.searchParams.get('token') ?? '');
      if (!csv) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '账单文件不存在或已过期');
      return [200, csv, 'text/plain;charset=utf-8', true];
    }
    throw new ApiError(404, 'NOT_FOUND', 'no route');
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    let status;
    let payload;
    let type = 'application/json';
    let unsigned = false;
    try {
      const body = await readBody(req);
      const r = await route(req, url, body);
      [status, payload] = r;
      if (r[2]) type = r[2];
      unsigned = Boolean(r[3]) || url.pathname.startsWith('/_mock/');
    } catch (e) {
      status = e instanceof ApiError ? e.status : 500;
      payload = { code: e instanceof ApiError ? e.code : 'SYSTEM_ERROR', message: e instanceof ApiError ? e.message : String(e?.message ?? e) };
      unsigned = url.pathname.startsWith('/_mock/');
    }
    const text = typeof payload === 'string' ? payload : JSON.stringify(payload);
    const headers = { 'Content-Type': type };
    if (!unsigned && status !== 204) Object.assign(headers, signedHeaders(text));
    if (status === 204) {
      res.writeHead(204, unsigned ? {} : signedHeaders(''));
      res.end();
    } else {
      res.writeHead(status, { ...headers, 'Content-Length': Buffer.byteLength(text) });
      res.end(text);
    }
    if (url.pathname !== '/_mock/health') log(`${req.method} ${url.pathname} ${status}${payload?.code ? ' ' + payload.code : ''}`);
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
  const port = Number(process.env.PORT ?? 12120);
  createMockServer().listen(port, () => console.log(`wechatpay-mock listening on ${port}`));
}
