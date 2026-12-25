// PayPal REST 本地模拟服务（开发期没有 PayPal 沙箱账号，仿 easypost-mock 的做法；用户决定 2026-11-03，迭代 5 切片 5E）。
// 只用 Node 22 标准库。状态默认在内存；设置 PAYPAL_MOCK_STATE_FILE 时落盘为 JSON（先写临时文件再 rename，原子替换），重启后恢复订单、
// capture、退款、争议、交易明细与事件（dev / staging 的 compose 挂卷，避免部署后对账出现 LOCAL_ONLY 假差异，UAT E19）。
// webhook 签名密钥仍只在内存、每次启动重新生成。接口清单、可预测失败、验签方式与环境变量见同目录 README.md。
//
// 与官方的对应：OAuth2 client_credentials、Orders v2（create / get / authorize / capture）、Payments v2（captures / refunds）、
// Webhooks（事件信封、PAYPAL-TRANSMISSION-* 头、verify-webhook-signature、webhooks-events 补拉）、Transaction Search、Disputes。
// 字段名、id 形态（17 位大写字母数字）、金额为字符串、错误体 {name, message, debug_id, details[]} 与官方一致。
// /_mock/* 与 /checkoutnow 是模拟服务自己的控制接口与模拟批准页，不是 PayPal 官方接口。
//
// webhook 签名：启动时生成一对 RSA 2048 测试密钥（只在内存，不落盘、不进仓库），按 PayPal 规则签名
//   签名串 = transmission_id|transmission_time|webhook_id|crc32(原始请求体，十进制无符号)，算法 SHA256withRSA，base64。
// 适配器用 POST /v1/notifications/verify-webhook-signature 校验（PayPal 推荐的“API 验签”模式）；证书链本地验签模式 mock 不支持
// （Node 标准库不能签发 X.509 证书），见 README。
//
// 日志不打印请求体（付款人姓名、邮箱属于个人信息），只打印方法、路径与状态码。

import http from 'node:http';
import { createSign, createVerify, generateKeyPairSync, randomBytes, randomUUID, createHash } from 'node:crypto';
import { crc32 } from 'node:zlib';
import { pathToFileURL } from 'node:url';
import { existsSync, readFileSync, renameSync, writeFileSync, mkdirSync } from 'node:fs';
import { dirname } from 'node:path';

const ID_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';
const WEBHOOK_TIMEOUT_MS = 10000;
const TOKEN_TTL_SECONDS = 32400; // PayPal access token 约 9 小时
const IDEMPOTENCY_TTL_MS = 6 * 3600 * 1000; // PayPal-Request-Id 至少保留 6 小时（官方 72 小时内有效，取保守值）
const REFUND_WINDOW_DAYS = 180; // PayPal 可退期限 180 天
// PayPal 美国标准结账费率（2026 公开价目：3.49% + $0.49），用于生成可断言的手续费
const FEE_PERCENT = 3.49;
const FEE_FIXED_CENTS = 49;

/** PayPal 风格 id：17 位大写字母数字（订单、capture、refund、authorization）。 */
export function ppId(len = 17) {
  const bytes = randomBytes(len);
  let s = '';
  for (let i = 0; i < len; i++) s += ID_ALPHABET[bytes[i] % ID_ALPHABET.length];
  return s;
}

/** 金额字符串 → 分（只接受 PayPal 允许的格式：整数或两位小数）。 */
function toCents(value) {
  if (typeof value !== 'string' || !/^\d{1,10}(\.\d{1,2})?$/.test(value)) return null;
  const [w, f = ''] = value.split('.');
  return Number(w) * 100 + Number((f + '00').slice(0, 2));
}

function money(cents, currency = 'USD') {
  return { currency_code: currency, value: (cents / 100).toFixed(2) };
}

/** 手续费：3.49% 四舍五入到分 + 49 分。 */
export function paypalFeeCents(grossCents) {
  return Math.round((grossCents * FEE_PERCENT) / 100) + FEE_FIXED_CENTS;
}

function iso(ms = Date.now()) {
  return new Date(ms).toISOString().replace(/\.\d{3}Z$/, 'Z');
}

/** PayPal 签名串：transmission_id|transmission_time|webhook_id|crc32(body)。 */
export function signatureBase(transmissionId, time, webhookId, body) {
  return `${transmissionId}|${time}|${webhookId}|${crc32(body) >>> 0}`;
}

class ApiError extends Error {
  constructor(status, name, message, details = []) {
    super(message);
    this.status = status;
    this.name = name;
    this.details = details;
  }
}

function unprocessable(issue, description, field) {
  return new ApiError(422, 'UNPROCESSABLE_ENTITY', 'The requested action could not be performed, semantically incorrect, or failed business validation.', [
    { ...(field ? { field, location: 'body' } : {}), issue, description },
  ]);
}

function notFound(issue = 'INVALID_RESOURCE_ID', description = 'Specified resource ID does not exist. Please check the resource ID and try again.') {
  return new ApiError(404, 'RESOURCE_NOT_FOUND', 'The specified resource does not exist.', [{ issue, description }]);
}

function badRequest(issue, description, field) {
  return new ApiError(400, 'INVALID_REQUEST', 'Request is not well-formed, syntactically incorrect, or violates schema.', [
    { ...(field ? { field, location: 'body' } : {}), issue, description },
  ]);
}

export function createMockServer(options = {}) {
  const cfg = {
    clientId: options.clientId ?? process.env.PAYPAL_MOCK_CLIENT_ID ?? '',
    clientSecret: options.clientSecret ?? process.env.PAYPAL_MOCK_CLIENT_SECRET ?? '',
    webhookUrl: options.webhookUrl ?? process.env.PAYPAL_MOCK_WEBHOOK_URL ?? '',
    webhookId: options.webhookId ?? process.env.PAYPAL_MOCK_WEBHOOK_ID ?? 'WH-MOCK-0000000000000000',
    publicBaseUrl: options.publicBaseUrl ?? process.env.PAYPAL_MOCK_PUBLIC_BASE_URL ?? '',
    // 状态文件（为空 = 只在内存）；写入防抖 persistDelayMs 毫秒
    stateFile: options.stateFile ?? process.env.PAYPAL_MOCK_STATE_FILE ?? '',
    persistDelayMs: options.persistDelayMs ?? 200,
    log: options.log ?? ((msg) => console.log(msg)),
  };
  // 测试密钥对：每次启动新生成，只在内存（不是密钥材料，不进仓库）
  const keys = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const publicKeyPem = keys.publicKey.export({ type: 'spki', format: 'pem' });

  const state = {
    tokens: new Map(), // access_token → expires_at(ms)
    orders: new Map(),
    captures: new Map(), // capture id → { capture, orderId }
    refunds: new Map(), // refund id → { refund, captureId }
    authorizations: new Map(),
    disputes: new Map(),
    idempotency: new Map(), // `${scope}:${requestId}` → { at, status, body }
    events: [], // 已生成的 webhook 事件（补拉接口按时间返回），最多 1000 条
    deliveries: [], // 最近 50 次投递记录
    transmissions: new Map(), // transmission_id → { body, sig, time }，verify-webhook-signature 用
    transactions: [], // Transaction Search 明细
    nextRefund: null, // 下一笔退款的结果（PENDING / FAILED）
    payerSeq: 0,
  };

  // ---------- 状态落盘（UAT E19） ----------

  /** 落盘的部分：签名用的 transmissions 与投递记录不落（密钥重启即换，旧签名本来就无法再验）。 */
  const PERSISTED_MAPS = ['tokens', 'orders', 'captures', 'refunds', 'authorizations', 'disputes', 'idempotency'];
  let persistTimer = null;

  function snapshot() {
    const out = { version: 1, savedAt: new Date().toISOString() };
    for (const k of PERSISTED_MAPS) out[k] = [...state[k].entries()];
    out.events = state.events;
    out.transactions = state.transactions;
    out.nextRefund = state.nextRefund;
    out.payerSeq = state.payerSeq;
    return out;
  }

  /** 原子写：先写同目录临时文件再 rename，进程中途被杀也不会留下半个文件。 */
  function flush() {
    if (persistTimer) {
      clearTimeout(persistTimer);
      persistTimer = null;
    }
    if (!cfg.stateFile) return;
    try {
      mkdirSync(dirname(cfg.stateFile), { recursive: true });
      const tmp = `${cfg.stateFile}.tmp-${process.pid}`;
      writeFileSync(tmp, JSON.stringify(snapshot()));
      renameSync(tmp, cfg.stateFile);
    } catch (e) {
      cfg.log(`state persist failed: ${e?.message || e}`);
    }
  }

  function markDirty() {
    if (!cfg.stateFile || persistTimer) return;
    persistTimer = setTimeout(flush, cfg.persistDelayMs);
    persistTimer.unref?.();
  }

  /** 读回状态；文件损坏时改名留存并以空状态启动（不让容器反复崩溃重启）。 */
  function restore() {
    if (!cfg.stateFile || !existsSync(cfg.stateFile)) return;
    let data;
    try {
      data = JSON.parse(readFileSync(cfg.stateFile, 'utf8'));
    } catch (e) {
      const kept = `${cfg.stateFile}.corrupt-${Date.now()}`;
      try {
        renameSync(cfg.stateFile, kept);
      } catch {
        // 改名失败时照样以空状态启动
      }
      cfg.log(`state file unreadable, starting empty (kept as ${kept}): ${e?.message || e}`);
      return;
    }
    for (const k of PERSISTED_MAPS) {
      if (Array.isArray(data[k])) state[k] = new Map(data[k]);
    }
    if (Array.isArray(data.events)) state.events = data.events;
    if (Array.isArray(data.transactions)) state.transactions = data.transactions;
    state.nextRefund = data.nextRefund ?? null;
    state.payerSeq = Number(data.payerSeq) || 0;
    // JSON 往返会把同一对象拆成两份：订单里的 capture / authorization 重新指向 Map 里的那一份，退款后订单查询才跟着变
    for (const o of state.orders.values()) {
      const p = o.purchase_units?.[0]?.payments;
      if (!p) continue;
      if (Array.isArray(p.captures)) p.captures = p.captures.map((c) => state.captures.get(c.id)?.capture ?? c);
      if (Array.isArray(p.authorizations)) {
        p.authorizations = p.authorizations.map((a) => state.authorizations.get(a.id)?.auth ?? a);
      }
    }
    cfg.log(`state restored from ${cfg.stateFile}: ${state.orders.size} orders, ${state.captures.size} captures, ${state.transactions.length} transactions`);
  }

  restore();

  // ---------- 公共 ----------

  function publicBase(req) {
    if (cfg.publicBaseUrl) return cfg.publicBaseUrl.replace(/\/$/, '');
    return `http://${req.headers.host || 'localhost:12113'}`;
  }

  function apiBase(req) {
    return `http://${req.headers.host || 'localhost:12113'}`;
  }

  function idempotent(req, scope, fn) {
    const key = req.headers['paypal-request-id'];
    if (!key) return fn();
    const k = `${scope}:${key}`;
    const hit = state.idempotency.get(k);
    if (hit && Date.now() - hit.at < IDEMPOTENCY_TTL_MS) return [hit.status, hit.body];
    const result = fn();
    // 只缓存成功结果：失败（如 422）可用同一请求号重试，与官方一致
    if (result[0] < 400) state.idempotency.set(k, { at: Date.now(), status: result[0], body: result[1] });
    return result;
  }

  // ---------- 订单 ----------

  function orderLinks(req, o) {
    const base = apiBase(req);
    const links = [{ href: `${base}/v2/checkout/orders/${o.id}`, rel: 'self', method: 'GET' }];
    if (o.status === 'CREATED' || o.status === 'PAYER_ACTION_REQUIRED') {
      links.push({ href: `${publicBase(req)}/checkoutnow?token=${o.id}`, rel: 'approve', method: 'GET' });
    }
    if (o.status === 'APPROVED') {
      links.push({ href: `${base}/v2/checkout/orders/${o.id}/${o.intent === 'AUTHORIZE' ? 'authorize' : 'capture'}`, rel: o.intent === 'AUTHORIZE' ? 'authorize' : 'capture', method: 'POST' });
    }
    return links;
  }

  function publicOrder(req, o) {
    const out = {
      id: o.id,
      intent: o.intent,
      status: o.status,
      purchase_units: o.purchase_units,
      create_time: o.create_time,
      update_time: o.update_time,
      links: orderLinks(req, o),
    };
    if (o.payer) {
      out.payer = o.payer;
      out.payment_source = {
        paypal: {
          email_address: o.payer.email_address,
          account_id: o.payer.payer_id,
          account_status: 'VERIFIED',
          name: o.payer.name,
          address: { country_code: 'US' },
        },
      };
    }
    return out;
  }

  function createOrder(req, body) {
    const intent = body.intent;
    if (intent !== 'CAPTURE' && intent !== 'AUTHORIZE') {
      throw badRequest('INVALID_PARAMETER_VALUE', 'intent must be CAPTURE or AUTHORIZE.', '/intent');
    }
    const units = Array.isArray(body.purchase_units) ? body.purchase_units : [];
    if (units.length !== 1) {
      // 一期只用一个 purchase unit（PayPal 支持多个；多商家二期再说）
      throw badRequest('MISSING_REQUIRED_PARAMETER', 'Exactly one purchase unit is supported by the mock.', '/purchase_units');
    }
    const u = units[0];
    const amount = u.amount || {};
    const cents = toCents(amount.value);
    if (!amount.currency_code || cents === null) {
      throw badRequest('INVALID_PARAMETER_SYNTAX', 'amount.value must be a decimal string with at most two fractional digits.', '/purchase_units/@reference_id==\'default\'/amount/value');
    }
    if (amount.currency_code !== 'USD') {
      throw unprocessable('CURRENCY_NOT_SUPPORTED', 'Currency code is not supported by the mock (USD only).', '/purchase_units/@reference_id==\'default\'/amount/currency_code');
    }
    if (cents <= 0) {
      throw unprocessable('CANNOT_BE_ZERO_OR_NEGATIVE', 'Must be greater than zero.', '/purchase_units/@reference_id==\'default\'/amount/value');
    }
    const now = iso();
    const ctx = body.payment_source?.paypal?.experience_context ?? body.application_context ?? {};
    const o = {
      id: ppId(),
      intent,
      status: 'CREATED',
      purchase_units: [
        {
          reference_id: u.reference_id || 'default',
          amount: money(cents, amount.currency_code),
          ...(u.custom_id ? { custom_id: String(u.custom_id).slice(0, 127) } : {}),
          ...(u.invoice_id ? { invoice_id: String(u.invoice_id).slice(0, 127) } : {}),
          ...(u.description ? { description: String(u.description).slice(0, 127) } : {}),
          ...(u.soft_descriptor ? { soft_descriptor: String(u.soft_descriptor).slice(0, 22) } : {}),
          payee: { merchant_id: 'MOCKMERCHANT01', email_address: 'merchant@example.com' },
        },
      ],
      return_url: ctx.return_url || null,
      cancel_url: ctx.cancel_url || null,
      create_time: now,
      update_time: now,
      payer: null,
      outcome: 'approve',
      cents,
      currency: amount.currency_code,
    };
    state.orders.set(o.id, o);
    return [201, publicOrder(req, o)];
  }

  /** 模拟买家在 PayPal 批准：outcome = approve（capture 成功）/ decline（capture 时 INSTRUMENT_DECLINED）/ pending（capture PENDING）。 */
  function approveOrder(o, payerLabel, outcome) {
    if (o.status !== 'CREATED' && o.status !== 'PAYER_ACTION_REQUIRED' && o.status !== 'APPROVED') {
      throw unprocessable('ORDER_ALREADY_COMPLETED', 'The order cannot be approved in its current state.');
    }
    if (!['approve', 'decline', 'pending'].includes(outcome)) {
      throw badRequest('INVALID_PARAMETER_VALUE', 'outcome must be approve, decline or pending.');
    }
    // 付款人 id 由标签确定（同一标签 = 同一 PayPal 账户）；不传时取订单 custom_id（同一买家同一账户），再不行则新账户
    const label = payerLabel || o.purchase_units[0].custom_id || `payer-${++state.payerSeq}`;
    const payerId = createHash('sha256').update(`payer:${label}`).digest('hex').toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 13);
    o.payer = {
      name: { given_name: 'Mock', surname: 'Buyer' },
      email_address: `sb-${payerId.toLowerCase()}@personal.example.com`,
      payer_id: payerId,
      address: { country_code: 'US' },
    };
    o.status = 'APPROVED';
    o.outcome = outcome;
    o.update_time = iso();
    return o;
  }

  function captureOrder(req, o) {
    if (o.intent !== 'CAPTURE') throw unprocessable('ACTION_DOES_NOT_MATCH_INTENT', 'Order was created with an intent of AUTHORIZE. Please use /authorize.');
    if (o.status === 'COMPLETED') throw unprocessable('ORDER_ALREADY_CAPTURED', 'Order already captured. If intent=CAPTURE only one capture per order is allowed.');
    if (o.status !== 'APPROVED') throw unprocessable('ORDER_NOT_APPROVED', 'Payer has not yet approved the Order for payment.');
    if (o.outcome === 'decline') {
      // 官方：资金来源被拒，订单回到可重新批准的状态（买家可在 PayPal 换资金来源）
      o.status = 'PAYER_ACTION_REQUIRED';
      o.outcome = 'approve';
      o.update_time = iso();
      throw unprocessable('INSTRUMENT_DECLINED', 'The instrument presented was either declined by the processor or bank, or it can\'t be used for this payment.');
    }
    const now = iso();
    const fee = paypalFeeCents(o.cents);
    const pending = o.outcome === 'pending';
    const capture = {
      id: ppId(),
      status: pending ? 'PENDING' : 'COMPLETED',
      ...(pending ? { status_details: { reason: 'PENDING_REVIEW' } } : {}),
      amount: money(o.cents, o.currency),
      final_capture: true,
      seller_protection: { status: 'ELIGIBLE', dispute_categories: ['ITEM_NOT_RECEIVED', 'UNAUTHORIZED_TRANSACTION'] },
      ...(pending
        ? {}
        : {
            seller_receivable_breakdown: {
              gross_amount: money(o.cents, o.currency),
              paypal_fee: money(fee, o.currency),
              net_amount: money(o.cents - fee, o.currency),
            },
          }),
      ...(o.purchase_units[0].custom_id ? { custom_id: o.purchase_units[0].custom_id } : {}),
      ...(o.purchase_units[0].invoice_id ? { invoice_id: o.purchase_units[0].invoice_id } : {}),
      supplementary_data: { related_ids: { order_id: o.id } },
      create_time: now,
      update_time: now,
      created_ms: Date.now(),
      refunded_cents: 0,
    };
    state.captures.set(capture.id, { capture, orderId: o.id });
    o.purchase_units[0].payments = { captures: [capture] };
    o.status = 'COMPLETED';
    o.update_time = now;
    if (!pending) {
      addTransaction({
        transaction_id: capture.id,
        transaction_event_code: 'T0006',
        gross: o.cents,
        fee: -fee,
        status: 'S',
        invoice_id: capture.invoice_id,
        custom_field: capture.custom_id,
        paypal_account_id: o.payer?.payer_id,
      });
    }
    emitInBackground(req, pending ? 'PAYMENT.CAPTURE.PENDING' : 'PAYMENT.CAPTURE.COMPLETED', 'capture', publicCapture(req, capture), `Payment ${pending ? 'pending' : 'completed'} for $ ${capture.amount.value} USD`);
    return [201, publicOrder(req, o)];
  }

  function authorizeOrder(req, o) {
    if (o.intent !== 'AUTHORIZE') throw unprocessable('ACTION_DOES_NOT_MATCH_INTENT', 'Order was created with an intent of CAPTURE. Please use /capture.');
    if (o.status !== 'APPROVED') throw unprocessable('ORDER_NOT_APPROVED', 'Payer has not yet approved the Order for payment.');
    const now = iso();
    const auth = {
      id: ppId(),
      status: 'CREATED',
      amount: money(o.cents, o.currency),
      expiration_time: iso(Date.now() + 29 * 86400000),
      supplementary_data: { related_ids: { order_id: o.id } },
      create_time: now,
      update_time: now,
    };
    state.authorizations.set(auth.id, { auth, orderId: o.id });
    o.purchase_units[0].payments = { authorizations: [auth] };
    o.status = 'COMPLETED';
    o.update_time = now;
    return [201, publicOrder(req, o)];
  }

  function publicCapture(req, c) {
    const { created_ms, refunded_cents, ...rest } = c;
    const base = apiBase(req);
    return {
      ...rest,
      links: [
        { href: `${base}/v2/payments/captures/${c.id}`, rel: 'self', method: 'GET' },
        { href: `${base}/v2/payments/captures/${c.id}/refund`, rel: 'refund', method: 'POST' },
        { href: `${base}/v2/checkout/orders/${c.supplementary_data.related_ids.order_id}`, rel: 'up', method: 'GET' },
      ],
    };
  }

  // ---------- 退款 ----------

  function refundCapture(req, entry, body) {
    const c = entry.capture;
    if (c.status === 'PENDING' || c.status === 'DECLINED' || c.status === 'FAILED') {
      throw unprocessable('CAPTURE_NOT_REFUNDABLE', 'The capture is not in a refundable state.');
    }
    if (Date.now() - c.created_ms > REFUND_WINDOW_DAYS * 86400000) {
      throw unprocessable('REFUND_TIME_LIMIT_EXCEEDED', 'You are over the time limit to perform a refund on this capture.');
    }
    const captured = toCents(c.amount.value);
    const remaining = captured - c.refunded_cents;
    if (remaining <= 0) throw unprocessable('CAPTURE_FULLY_REFUNDED', 'The capture has already been fully refunded.');
    let cents = remaining;
    if (body.amount) {
      cents = toCents(body.amount.value);
      if (cents === null || !body.amount.currency_code) throw badRequest('INVALID_PARAMETER_SYNTAX', 'amount.value must be a decimal string.', '/amount/value');
      if (body.amount.currency_code !== c.amount.currency_code) throw unprocessable('REFUND_CURRENCY_MISMATCH', 'Refund currency must match the capture currency.', '/amount/currency_code');
      if (cents <= 0) throw unprocessable('CANNOT_BE_ZERO_OR_NEGATIVE', 'Must be greater than zero.', '/amount/value');
      if (cents > remaining) throw unprocessable('REFUND_AMOUNT_EXCEEDED', 'The refund amount must be less than or equal to the capture amount that has not yet been refunded.', '/amount/value');
    }
    const mode = state.nextRefund;
    state.nextRefund = null;
    const status = mode || 'COMPLETED';
    const now = iso();
    const refund = {
      id: ppId(),
      status,
      ...(status === 'PENDING' ? { status_details: { reason: 'ECHECK' } } : {}),
      amount: money(cents, c.amount.currency_code),
      ...(body.invoice_id ? { invoice_id: String(body.invoice_id).slice(0, 127) } : {}),
      ...(body.note_to_payer ? { note_to_payer: String(body.note_to_payer).slice(0, 255) } : {}),
      // 美国自 2021 起退款不退还手续费：paypal_fee 为 0
      seller_payable_breakdown: {
        gross_amount: money(cents, c.amount.currency_code),
        paypal_fee: money(0, c.amount.currency_code),
        net_amount: money(cents, c.amount.currency_code),
        total_refunded_amount: money(c.refunded_cents + (status === 'FAILED' ? 0 : cents), c.amount.currency_code),
      },
      create_time: now,
      update_time: now,
      capture_id: c.id,
    };
    state.refunds.set(refund.id, { refund, captureId: c.id });
    if (status !== 'FAILED') applyRefund(req, c, refund);
    else emitInBackground(req, 'PAYMENT.REFUND.FAILED', 'refund', publicRefund(req, refund), `A $ ${refund.amount.value} USD refund failed`);
    return [201, publicRefund(req, refund)];
  }

  /** 退款计入 capture；COMPLETED 时记交易明细并投递 PAYMENT.CAPTURE.REFUNDED，PENDING 时投递 PAYMENT.REFUND.PENDING。 */
  function applyRefund(req, c, refund) {
    const cents = toCents(refund.amount.value);
    if (refund.status === 'PENDING') {
      c.refunded_cents += cents; // 处理中也占用可退额度（与官方一致）
      emitInBackground(req, 'PAYMENT.REFUND.PENDING', 'refund', publicRefund(req, refund), `A $ ${refund.amount.value} USD refund is pending`);
      refund.counted = true;
      return;
    }
    if (!refund.counted) c.refunded_cents += cents;
    refund.counted = true;
    c.status = c.refunded_cents >= toCents(c.amount.value) ? 'REFUNDED' : 'PARTIALLY_REFUNDED';
    c.update_time = iso();
    addTransaction({
      transaction_id: refund.id,
      transaction_event_code: 'T1107',
      gross: -cents,
      fee: 0,
      status: 'S',
      invoice_id: refund.invoice_id,
      paypal_reference_id: c.id,
    });
    emitInBackground(req, 'PAYMENT.CAPTURE.REFUNDED', 'refund', publicRefund(req, refund), `A $ ${refund.amount.value} USD capture payment was refunded`);
  }

  function publicRefund(req, r) {
    const { capture_id, counted, ...rest } = r;
    const base = apiBase(req);
    return {
      ...rest,
      links: [
        { href: `${base}/v2/payments/refunds/${r.id}`, rel: 'self', method: 'GET' },
        { href: `${base}/v2/payments/captures/${capture_id}`, rel: 'up', method: 'GET' },
      ],
    };
  }

  // ---------- 争议 ----------

  const DISPUTE_STAGES = ['INQUIRY', 'CHARGEBACK', 'PRE_ARBITRATION', 'ARBITRATION'];
  const DISPUTE_STATUSES = ['OPEN', 'WAITING_FOR_BUYER_RESPONSE', 'WAITING_FOR_SELLER_RESPONSE', 'UNDER_REVIEW', 'RESOLVED', 'OTHER'];
  const DISPUTE_OUTCOMES = ['RESOLVED_BUYER_FAVOUR', 'RESOLVED_SELLER_FAVOUR', 'RESOLVED_WITH_PAYOUT', 'CANCELED_BY_BUYER', 'ACCEPTED', 'DENIED', 'NONE'];

  function createDispute(req, body) {
    const entry = state.captures.get(body.capture_id);
    if (!entry) throw notFound();
    const c = entry.capture;
    const stage = body.stage || 'CHARGEBACK';
    if (!DISPUTE_STAGES.includes(stage)) throw badRequest('INVALID_PARAMETER_VALUE', `stage must be one of ${DISPUTE_STAGES.join(', ')}`);
    const cents = body.amount ? toCents(String(body.amount)) : toCents(c.amount.value);
    if (cents === null || cents <= 0) throw badRequest('INVALID_PARAMETER_VALUE', 'amount must be a positive decimal string.');
    const now = iso();
    const d = {
      dispute_id: `PP-D-${100000 + Math.floor(Math.random() * 899999)}`,
      create_time: now,
      update_time: now,
      disputed_transactions: [
        {
          seller_transaction_id: c.id,
          create_time: c.create_time,
          transaction_status: 'COMPLETED',
          gross_amount: c.amount,
          ...(c.invoice_id ? { invoice_number: c.invoice_id } : {}),
          custom: c.custom_id,
        },
      ],
      reason: body.reason || 'MERCHANDISE_OR_SERVICE_NOT_RECEIVED',
      status: stage === 'INQUIRY' ? 'WAITING_FOR_SELLER_RESPONSE' : 'WAITING_FOR_SELLER_RESPONSE',
      dispute_amount: money(cents, c.amount.currency_code),
      dispute_life_cycle_stage: stage,
      dispute_channel: body.channel || (stage === 'CHARGEBACK' ? 'EXTERNAL' : 'INTERNAL'),
      seller_response_due_date: iso(Date.now() + 10 * 86400000),
      evidences: [],
      fund_movements: [],
    };
    state.disputes.set(d.dispute_id, d);
    if (stage !== 'INQUIRY') placeHold(d, cents, c.id);
    return d;
  }

  // 与沙箱一致（2026-12-04 裁决核实）：正式争议只冻结（T1110 状态 P、fund_movements HOLD_PLACED），钱没有离开账户
  function placeHold(d, cents, captureId) {
    addTransaction({ transaction_id: ppId(), transaction_event_code: 'T1110', gross: -cents, fee: 0, status: 'P', paypal_reference_id: captureId });
    fundMove(d, 'SELLER', 'DEBIT', 'HOLD_PLACED', cents);
    d.held = true;
  }

  function fundMove(d, party, type, reason, cents) {
    (d.fund_movements ||= []).push({ party, amount: money(cents, d.dispute_amount.currency_code), initiated_time: iso(), type, reason });
  }

  const DISPUTE_FEE_CENTS = 1500;

  function advanceDispute(req, d, q) {
    const stage = q.get('stage');
    const status = q.get('status');
    const outcome = q.get('outcome');
    if (stage && !DISPUTE_STAGES.includes(stage)) throw badRequest('INVALID_PARAMETER_VALUE', `stage must be one of ${DISPUTE_STAGES.join(', ')}`);
    if (status && !DISPUTE_STATUSES.includes(status)) throw badRequest('INVALID_PARAMETER_VALUE', `status must be one of ${DISPUTE_STATUSES.join(', ')}`);
    if (outcome && !DISPUTE_OUTCOMES.includes(outcome)) throw badRequest('INVALID_PARAMETER_VALUE', `outcome must be one of ${DISPUTE_OUTCOMES.join(', ')}`);
    if (d.status === 'RESOLVED') throw unprocessable('DISPUTE_ALREADY_RESOLVED', 'The dispute has already been resolved.');
    const cents = toCents(d.dispute_amount.value);
    const captureId = d.disputed_transactions[0].seller_transaction_id;
    if (stage) {
      d.dispute_life_cycle_stage = stage;
      if (stage !== 'INQUIRY' && !d.held) placeHold(d, cents, captureId);
    }
    if (outcome) {
      d.status = 'RESOLVED';
      d.dispute_outcome = { outcome_code: outcome, amount_refunded: outcome === 'RESOLVED_SELLER_FAVOUR' || outcome === 'CANCELED_BY_BUYER' || outcome === 'DENIED' ? money(0) : d.dispute_amount };
      // 卖家出钱：买家胜诉与卖家接受；RESOLVED_WITH_PAYOUT 由 PayPal 赔付买家，卖家不出钱
      const sellerPays = ['RESOLVED_BUYER_FAVOUR', 'ACCEPTED'].includes(outcome);
      const wasHeld = d.held;
      if (d.held) {
        // 释放冻结（T1111 状态 D）
        addTransaction({ transaction_id: ppId(), transaction_event_code: 'T1111', gross: cents, fee: 0, status: 'D', paypal_reference_id: captureId });
        d.held = false;
        if (!sellerPays) fundMove(d, 'SELLER', 'CREDIT', 'HOLD_RELEASED', cents);
      }
      if (sellerPays) {
        // 正式扣回（T1106 Payment reversal）；索赔阶段裁决买家胜另收争议费（T0114，沙箱 $15）
        fundMove(d, 'BUYER', 'CREDIT', 'DISPUTE_SETTLEMENT', cents);
        fundMove(d, 'SELLER', 'DEBIT', 'DISPUTE_SETTLEMENT', cents);
        addTransaction({ transaction_id: ppId(), transaction_event_code: 'T1106', gross: -cents, fee: 0, status: 'S', paypal_reference_id: captureId });
        if (wasHeld && outcome === 'RESOLVED_BUYER_FAVOUR') {
          fundMove(d, 'SELLER', 'DEBIT', 'DISPUTE_FEE', DISPUTE_FEE_CENTS);
          addTransaction({ transaction_id: ppId(), transaction_event_code: 'T0114', gross: -DISPUTE_FEE_CENTS, fee: 0, status: 'S', paypal_reference_id: captureId });
        }
      }
    } else if (status) {
      d.status = status;
    }
    d.update_time = iso();
    const type = d.status === 'RESOLVED' ? 'CUSTOMER.DISPUTE.RESOLVED' : 'CUSTOMER.DISPUTE.UPDATED';
    return { type, d };
  }

  function publicDispute(req, d) {
    const { held, ...rest } = d;
    return {
      ...rest,
      links: [{ href: `${apiBase(req)}/v1/customer/disputes/${d.dispute_id}`, rel: 'self', method: 'GET' }],
    };
  }

  // ---------- 交易明细（Transaction Search） ----------

  function addTransaction({ transaction_id, transaction_event_code, gross, fee, status, invoice_id, custom_field, paypal_reference_id, paypal_account_id }) {
    const now = iso();
    state.transactions.push({
      transaction_info: {
        ...(paypal_account_id ? { paypal_account_id } : {}),
        transaction_id,
        ...(paypal_reference_id ? { paypal_reference_id, paypal_reference_id_type: 'TXN' } : {}),
        transaction_event_code,
        transaction_initiation_date: now.replace('Z', '+0000'),
        transaction_updated_date: now.replace('Z', '+0000'),
        transaction_amount: signedMoney(gross),
        fee_amount: signedMoney(fee),
        transaction_status: status,
        ...(invoice_id ? { invoice_id } : {}),
        ...(custom_field ? { custom_field } : {}),
        protection_eligibility: '01',
      },
      at: Date.now(),
    });
  }

  function signedMoney(cents) {
    const sign = cents < 0 ? '-' : '';
    return { currency_code: 'USD', value: `${sign}${(Math.abs(cents) / 100).toFixed(2)}` };
  }

  /** ISO 8601，接受 PayPal 文档的 +0000 / -0700 写法（无冒号的时区偏移）。 */
  function parseTime(s) {
    return Date.parse(String(s || '').replace(/([+-]\d{2})(\d{2})$/, '$1:$2'));
  }

  function searchTransactions(url) {
    const start = parseTime(url.searchParams.get('start_date'));
    const end = parseTime(url.searchParams.get('end_date'));
    if (Number.isNaN(start) || Number.isNaN(end)) {
      throw badRequest('INVALID_REQUEST', 'start_date and end_date are required (ISO 8601).');
    }
    if (end <= start) throw badRequest('INVALID_REQUEST', 'end_date must be after start_date.');
    if (end - start > 31 * 86400000) throw badRequest('INVALID_REQUEST', 'Date range is greater than 31 days.');
    const pageSize = Math.min(Math.max(Number(url.searchParams.get('page_size') || 100), 1), 500);
    const page = Math.max(Number(url.searchParams.get('page') || 1), 1);
    const all = state.transactions.filter((t) => t.at >= start && t.at < end).map((t) => ({ transaction_info: t.transaction_info }));
    const totalPages = Math.max(Math.ceil(all.length / pageSize), 1);
    return {
      transaction_details: all.slice((page - 1) * pageSize, page * pageSize),
      account_number: 'MOCKMERCHANT01',
      start_date: new Date(start).toISOString().replace(/\.\d{3}Z$/, '+0000'),
      end_date: new Date(end).toISOString().replace(/\.\d{3}Z$/, '+0000'),
      last_refreshed_datetime: iso().replace('Z', '+0000'),
      page,
      total_items: all.length,
      total_pages: totalPages,
      links: [],
    };
  }

  // ---------- webhook ----------

  function makeEvent(req, eventType, resourceType, resource, summary) {
    return {
      id: `WH-${ppId(17)}-${ppId(17)}`,
      event_version: '1.0',
      create_time: iso(),
      resource_type: resourceType,
      resource_version: resourceType === 'dispute' ? '1.1' : '2.0',
      event_type: eventType,
      summary,
      resource,
      links: [],
    };
  }

  function signedHeaders(req, body) {
    const transmissionId = randomUUID();
    const time = new Date().toISOString();
    const signer = createSign('RSA-SHA256');
    signer.update(signatureBase(transmissionId, time, cfg.webhookId, body));
    const sig = signer.sign(keys.privateKey, 'base64');
    state.transmissions.set(transmissionId, { body, sig, time });
    if (state.transmissions.size > 2000) state.transmissions.delete(state.transmissions.keys().next().value);
    return {
      'Content-Type': 'application/json',
      'User-Agent': 'PayPal/AUHD-214.0-58361001 (mock)',
      'PAYPAL-TRANSMISSION-ID': transmissionId,
      'PAYPAL-TRANSMISSION-TIME': time,
      'PAYPAL-TRANSMISSION-SIG': sig,
      'PAYPAL-CERT-URL': `${publicBase(req)}/_mock/certs/webhook-public.pem`,
      'PAYPAL-AUTH-ALGO': 'SHA256withRSA',
      'PAYPAL-AUTH-VERSION': 'v2',
    };
  }

  async function deliver(req, event) {
    // 只序列化一次：签名、补拉与投递的是同一份字节
    const body = Buffer.from(JSON.stringify(event), 'utf8');
    const headers = signedHeaders(req, body);
    const record = { event_id: event.id, event_type: event.event_type, url: cfg.webhookUrl || null, at: iso(), headers, body: body.toString('utf8') };
    if (!cfg.webhookUrl) {
      record.delivered = false;
      record.reason = 'PAYPAL_MOCK_WEBHOOK_URL not set';
    } else {
      try {
        const res = await fetch(cfg.webhookUrl, { method: 'POST', headers, body, signal: AbortSignal.timeout(WEBHOOK_TIMEOUT_MS) });
        await res.arrayBuffer().catch(() => {});
        record.status_code = res.status;
        record.delivered = res.ok;
      } catch (e) {
        record.delivered = false;
        record.error = e?.cause?.code || e?.name || String(e);
      }
    }
    state.deliveries.push(record);
    if (state.deliveries.length > 50) state.deliveries.shift();
    cfg.log(`webhook ${event.event_type} ${event.id} -> ${record.status_code ?? record.error ?? record.reason}`);
    return record;
  }

  function emit(req, eventType, resourceType, resource, summary) {
    const event = makeEvent(req, eventType, resourceType, resource, summary);
    state.events.push({ event, at: Date.now() });
    if (state.events.length > 1000) state.events.shift();
    markDirty();
    return deliver(req, event);
  }

  function emitInBackground(req, ...args) {
    emit(req, ...args).catch(() => {});
  }

  function verifySignature(body) {
    const required = ['auth_algo', 'cert_url', 'transmission_id', 'transmission_sig', 'transmission_time', 'webhook_id', 'webhook_event'];
    for (const f of required) {
      if (body[f] === undefined || body[f] === null || body[f] === '') {
        throw badRequest('MISSING_REQUIRED_PARAMETER', `${f} is required.`, `/${f}`);
      }
    }
    const fail = { verification_status: 'FAILURE' };
    if (body.auth_algo !== 'SHA256withRSA' || body.webhook_id !== cfg.webhookId) return fail;
    if (!String(body.cert_url).endsWith('/_mock/certs/webhook-public.pem')) return fail;
    const sent = state.transmissions.get(body.transmission_id);
    // 原始字节：本服务投递过的取原文；否则按收到的事件重新序列化（紧凑 JSON）——与 PayPal 相同，事件被改写过就会失败
    const raw = sent ? sent.body : Buffer.from(JSON.stringify(body.webhook_event), 'utf8');
    if (sent) {
      let same;
      try {
        same = JSON.stringify(JSON.parse(sent.body.toString('utf8'))) === JSON.stringify(body.webhook_event);
      } catch {
        same = false;
      }
      if (!same) return fail;
    }
    const v = createVerify('RSA-SHA256');
    v.update(signatureBase(body.transmission_id, body.transmission_time, body.webhook_id, raw));
    let ok = false;
    try {
      ok = v.verify(keys.publicKey, String(body.transmission_sig), 'base64');
    } catch {
      ok = false;
    }
    return ok ? { verification_status: 'SUCCESS' } : fail;
  }

  function listEvents(req, url) {
    // 与官方一致（2026-12-25 沙箱实测）：时间只接受整秒，带小数秒回 400；每页最多 100 条
    for (const name of ['start_time', 'end_time']) {
      const v = url.searchParams.get(name);
      if (v && !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(Z|[+-]\d{2}:\d{2})$/.test(v)) {
        throw new ApiError(400, 'VALIDATION_ERROR', 'Invalid data provided', [
          { field: name, location: 'query', issue: 'Datetime needs to be in the ISO 8601 format specified in RFC 3339 section 5.6' },
        ]);
      }
    }
    if (Number(url.searchParams.get('page_size') || 10) > 100) {
      throw new ApiError(400, 'VALIDATION_ERROR', 'Invalid data provided', [
        { field: 'page_size', location: 'query', issue: 'must be less than or equal to 100' },
      ]);
    }
    const start = url.searchParams.get('start_time') ? Date.parse(url.searchParams.get('start_time')) : 0;
    const end = url.searchParams.get('end_time') ? Date.parse(url.searchParams.get('end_time')) : Date.now() + 1000;
    if (Number.isNaN(start) || Number.isNaN(end)) throw badRequest('INVALID_PARAMETER_SYNTAX', 'start_time / end_time must be ISO 8601.');
    const type = url.searchParams.get('event_type');
    const pageSize = Math.min(Math.max(Number(url.searchParams.get('page_size') || 10), 1), 100);
    const page = Math.max(Number(url.searchParams.get('page') || 1), 1);
    // 官方按创建时间倒序
    const all = state.events
      .filter((e) => e.at >= start && e.at < end && (!type || e.event.event_type === type))
      .map((e) => e.event)
      .reverse();
    const slice = all.slice((page - 1) * pageSize, page * pageSize);
    const links = [];
    if (page * pageSize < all.length) {
      const next = new URL(url.toString());
      next.searchParams.set('page', String(page + 1));
      links.push({ href: `${apiBase(req)}${next.pathname}${next.search}`, rel: 'next', method: 'GET' });
    }
    return { events: slice, count: slice.length, links };
  }

  // ---------- 模拟批准页 ----------

  function approvePage(o, done) {
    const esc = (s) => String(s).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[ch]);
    const amount = `$${o.purchase_units[0].amount.value} ${o.purchase_units[0].amount.currency_code}`;
    const ret = o.return_url ? `${o.return_url}${o.return_url.includes('?') ? '&' : '?'}token=${o.id}&PayerID=${o.payer?.payer_id ?? ''}` : '';
    const cancel = o.cancel_url ? `${o.cancel_url}${o.cancel_url.includes('?') ? '&' : '?'}token=${o.id}` : '';
    const body = done
      ? `<h1>${done === 'approved' ? 'Payment approved' : 'Payment canceled'}</h1>
<p>You can close this window.</p>
<script>
  (function () {
    var msg = { source: 'paypal-mock', status: ${JSON.stringify(done)}, orderID: ${JSON.stringify(o.id)}, payerID: ${JSON.stringify(o.payer?.payer_id ?? null)} };
    if (window.opener) { window.opener.postMessage(msg, '*'); setTimeout(function () { window.close(); }, 300); }
    else if (${JSON.stringify(done === 'approved' ? ret : cancel)}) { location.href = ${JSON.stringify(done === 'approved' ? ret : cancel)}; }
  })();
</script>`
      : `<h1>PayPal (mock)</h1>
<p>Pay <strong>${esc(amount)}</strong> to the merchant.</p>
<p class="note">This is a local PayPal simulator for development. No real money moves.</p>
<form method="post" action="/checkoutnow/${esc(o.id)}/approve"><button name="outcome" value="approve" data-testid="paypal-mock-approve">Approve payment</button>
<button name="outcome" value="decline" data-testid="paypal-mock-decline">Approve (card will be declined)</button></form>
<form method="post" action="/checkoutnow/${esc(o.id)}/cancel"><button data-testid="paypal-mock-cancel">Cancel and return</button></form>`;
    return Buffer.from(
      `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>PayPal (mock)</title>
<style>body{font-family:system-ui,sans-serif;max-width:28rem;margin:3rem auto;padding:0 1rem;color:#111}button{display:block;width:100%;margin:.5rem 0;padding:.75rem;border-radius:999px;border:1px solid #003087;background:#ffc439;font-weight:600;cursor:pointer}form+form button{background:#fff}.note{color:#555;font-size:.85rem}</style></head><body>${body}</body></html>`,
      'utf8',
    );
  }

  // ---------- 鉴权 ----------

  function checkClient(req) {
    const h = req.headers.authorization || '';
    if (!h.startsWith('Basic ')) return false;
    const [id, ...rest] = Buffer.from(h.slice(6), 'base64').toString('utf8').split(':');
    const secret = rest.join(':');
    if (!id || !secret) return false;
    if (cfg.clientId && id !== cfg.clientId) return false;
    if (cfg.clientSecret && secret !== cfg.clientSecret) return false;
    return true;
  }

  function checkBearer(req) {
    const h = req.headers.authorization || '';
    if (!h.startsWith('Bearer ')) return false;
    const exp = state.tokens.get(h.slice(7).trim());
    return exp !== undefined && exp > Date.now();
  }

  async function readRaw(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    return Buffer.concat(chunks);
  }

  async function readJson(req) {
    const raw = await readRaw(req);
    if (raw.length === 0) return {};
    try {
      return JSON.parse(raw.toString('utf8'));
    } catch {
      throw badRequest('MALFORMED_REQUEST_JSON', 'The request JSON is not well formed.');
    }
  }

  function orderOr404(id) {
    const o = state.orders.get(id);
    if (!o) throw notFound('INVALID_RESOURCE_ID', 'Specified resource ID does not exist. Please check the resource ID and try again.');
    return o;
  }

  // ---------- 路由 ----------

  async function route(req, url) {
    const path = url.pathname;
    const m = (re) => path.match(re);
    let r;

    // ---- 模拟控制接口（无需鉴权） ----
    if (req.method === 'GET' && path === '/_mock/health') return [200, { status: 'ok' }];
    if (req.method === 'GET' && path === '/_mock/webhooks') {
      // 默认只给摘要；full=1 带请求头与原文（测试与演示脚本重放用；事件不含卡信息）
      const full = url.searchParams.get('full') === '1';
      return [200, { deliveries: state.deliveries.map((d) => (full ? d : { event_id: d.event_id, event_type: d.event_type, url: d.url, at: d.at, status_code: d.status_code, delivered: d.delivered, error: d.error, reason: d.reason })) }];
    }
    if (req.method === 'GET' && path === '/_mock/certs/webhook-public.pem') return [200, Buffer.from(publicKeyPem), 'application/x-pem-file'];
    if (req.method === 'POST' && (r = m(/^\/_mock\/orders\/([A-Z0-9]+)\/approve$/))) {
      const o = approveOrder(orderOr404(r[1]), url.searchParams.get('payer'), url.searchParams.get('outcome') || 'approve');
      emitInBackground(req, 'CHECKOUT.ORDER.APPROVED', 'checkout-order', publicOrder(req, o), `An order has been approved by buyer`);
      return [200, publicOrder(req, o)];
    }
    if (req.method === 'POST' && (r = m(/^\/_mock\/captures\/([A-Z0-9]+)\/age$/))) {
      const e = state.captures.get(r[1]);
      if (!e) throw notFound();
      const days = Number(url.searchParams.get('days') || 0);
      e.capture.created_ms = Date.now() - days * 86400000;
      return [200, { id: r[1], age_days: days }];
    }
    if (req.method === 'POST' && (r = m(/^\/_mock\/captures\/([A-Z0-9]+)\/complete$/))) {
      // 处理中的 capture（approve 时 outcome=pending）推进到 COMPLETED 或 DECLINED，并投递对应事件
      const e = state.captures.get(r[1]);
      if (!e) throw notFound();
      const c = e.capture;
      if (c.status !== 'PENDING') throw unprocessable('CAPTURE_NOT_PENDING', 'Only pending captures can be completed.');
      const status = url.searchParams.get('status') || 'COMPLETED';
      if (!['COMPLETED', 'DECLINED'].includes(status)) throw badRequest('INVALID_PARAMETER_VALUE', 'status must be COMPLETED or DECLINED');
      c.status = status;
      delete c.status_details;
      c.update_time = iso();
      const cents = toCents(c.amount.value);
      if (status === 'COMPLETED') {
        const fee = paypalFeeCents(cents);
        c.seller_receivable_breakdown = {
          gross_amount: money(cents, c.amount.currency_code),
          paypal_fee: money(fee, c.amount.currency_code),
          net_amount: money(cents - fee, c.amount.currency_code),
        };
        addTransaction({ transaction_id: c.id, transaction_event_code: 'T0006', gross: cents, fee: -fee, status: 'S', invoice_id: c.invoice_id, custom_field: c.custom_id });
      }
      const type = status === 'COMPLETED' ? 'PAYMENT.CAPTURE.COMPLETED' : 'PAYMENT.CAPTURE.DECLINED';
      const webhook = await emit(req, type, 'capture', publicCapture(req, c), `Payment ${status.toLowerCase()} for $ ${c.amount.value} USD`);
      return [200, { capture: publicCapture(req, c), webhook }];
    }
    if (req.method === 'POST' && path === '/_mock/refunds/next') {
      const status = url.searchParams.get('status');
      if (!['PENDING', 'FAILED', 'COMPLETED'].includes(status)) throw badRequest('INVALID_PARAMETER_VALUE', 'status must be PENDING, FAILED or COMPLETED');
      state.nextRefund = status === 'COMPLETED' ? null : status;
      return [200, { next_refund: status }];
    }
    if (req.method === 'POST' && (r = m(/^\/_mock\/refunds\/([A-Z0-9]+)\/complete$/))) {
      const e = state.refunds.get(r[1]);
      if (!e) throw notFound();
      if (e.refund.status !== 'PENDING') throw unprocessable('REFUND_NOT_PENDING', 'Only pending refunds can be completed.');
      const status = url.searchParams.get('status') || 'COMPLETED';
      if (!['COMPLETED', 'FAILED'].includes(status)) throw badRequest('INVALID_PARAMETER_VALUE', 'status must be COMPLETED or FAILED');
      const c = state.captures.get(e.captureId).capture;
      e.refund.status = status;
      delete e.refund.status_details;
      e.refund.update_time = iso();
      let webhook;
      if (status === 'COMPLETED') {
        applyRefund(req, c, e.refund);
      } else {
        c.refunded_cents -= toCents(e.refund.amount.value);
        webhook = await emit(req, 'PAYMENT.REFUND.FAILED', 'refund', publicRefund(req, e.refund), `A $ ${e.refund.amount.value} USD refund failed`);
      }
      return [200, { refund: publicRefund(req, e.refund), webhook }];
    }
    if (req.method === 'POST' && path === '/_mock/disputes') {
      const body = await readJson(req);
      const d = createDispute(req, body);
      const webhook = await emit(req, 'CUSTOMER.DISPUTE.CREATED', 'dispute', publicDispute(req, d), `A new dispute opened with Case # ${d.dispute_id}`);
      return [201, { dispute: publicDispute(req, d), webhook }];
    }
    if (req.method === 'POST' && (r = m(/^\/_mock\/disputes\/([A-Z0-9-]+)\/advance$/))) {
      const d = state.disputes.get(r[1]);
      if (!d) throw notFound();
      const { type } = advanceDispute(req, d, url.searchParams);
      const webhook = await emit(req, type, 'dispute', publicDispute(req, d), `Dispute ${d.dispute_id} ${type === 'CUSTOMER.DISPUTE.RESOLVED' ? 'resolved' : 'updated'}`);
      return [200, { dispute: publicDispute(req, d), webhook }];
    }
    if (req.method === 'POST' && path === '/_mock/payouts') {
      // 提现到银行（T0400）：日对账的 PAYOUT 明细
      const cents = toCents(url.searchParams.get('amount') || '');
      if (cents === null || cents <= 0) throw badRequest('INVALID_PARAMETER_VALUE', 'amount must be a positive decimal string.');
      const id = ppId();
      addTransaction({ transaction_id: id, transaction_event_code: 'T0400', gross: -cents, fee: 0, status: 'S' });
      return [201, { transaction_id: id }];
    }
    if (req.method === 'POST' && (r = m(/^\/_mock\/webhooks\/([A-Za-z0-9-]+)\/resend$/))) {
      const e = state.events.find((x) => x.event.id === r[1]);
      if (!e) throw notFound();
      return [200, await deliver(req, e.event)];
    }
    if (req.method === 'POST' && path === '/_mock/oauth/expire-tokens') {
      state.tokens.clear();
      return [200, { expired: true }];
    }

    // ---- 模拟批准页（真实为 www.paypal.com/checkoutnow?token=…） ----
    if (req.method === 'GET' && path === '/checkoutnow') {
      const o = orderOr404(url.searchParams.get('token') || '');
      return [200, approvePage(o, null), 'text/html; charset=utf-8'];
    }
    if (req.method === 'POST' && (r = m(/^\/checkoutnow\/([A-Z0-9]+)\/(approve|cancel)$/))) {
      const o = orderOr404(r[1]);
      if (r[2] === 'cancel') return [200, approvePage(o, 'canceled'), 'text/html; charset=utf-8'];
      const form = new URLSearchParams((await readRaw(req)).toString('utf8'));
      approveOrder(o, null, form.get('outcome') === 'decline' ? 'decline' : 'approve');
      emitInBackground(req, 'CHECKOUT.ORDER.APPROVED', 'checkout-order', publicOrder(req, o), `An order has been approved by buyer`);
      return [200, approvePage(o, 'approved'), 'text/html; charset=utf-8'];
    }

    // ---- OAuth2 ----
    if (req.method === 'POST' && path === '/v1/oauth2/token') {
      const form = new URLSearchParams((await readRaw(req)).toString('utf8'));
      if (!checkClient(req)) {
        return [401, { error: 'invalid_client', error_description: 'Client Authentication failed' }];
      }
      if (form.get('grant_type') !== 'client_credentials') {
        return [400, { error: 'unsupported_grant_type', error_description: 'Grant Type is NULL' }];
      }
      const token = `A21AA${randomBytes(24).toString('base64url')}`;
      state.tokens.set(token, Date.now() + TOKEN_TTL_SECONDS * 1000);
      return [200, {
        scope: 'https://uri.paypal.com/services/payments/payment https://uri.paypal.com/services/payments/refund https://uri.paypal.com/services/disputes/read-seller https://uri.paypal.com/services/disputes/update-seller https://uri.paypal.com/services/reporting/search/read openid',
        access_token: token,
        token_type: 'Bearer',
        app_id: 'APP-MOCK00000000000',
        expires_in: TOKEN_TTL_SECONDS,
        nonce: `${iso()}${randomBytes(8).toString('hex')}`,
      }];
    }

    // ---- 其余 REST 接口须 Bearer ----
    if (!path.startsWith('/v1/') && !path.startsWith('/v2/')) throw notFound();
    if (!checkBearer(req)) {
      return [401, { error: 'invalid_token', error_description: 'Token signature verification failed' }];
    }

    if (req.method === 'POST' && path === '/v2/checkout/orders') {
      const body = await readJson(req);
      return idempotent(req, 'orders', () => createOrder(req, body));
    }
    if (req.method === 'GET' && (r = m(/^\/v2\/checkout\/orders\/([A-Z0-9]+)$/))) return [200, publicOrder(req, orderOr404(r[1]))];
    if (req.method === 'POST' && (r = m(/^\/v2\/checkout\/orders\/([A-Z0-9]+)\/capture$/))) {
      await readRaw(req);
      const o = orderOr404(r[1]);
      return idempotent(req, `capture:${o.id}`, () => captureOrder(req, o));
    }
    if (req.method === 'POST' && (r = m(/^\/v2\/checkout\/orders\/([A-Z0-9]+)\/authorize$/))) {
      await readRaw(req);
      const o = orderOr404(r[1]);
      return idempotent(req, `authorize:${o.id}`, () => authorizeOrder(req, o));
    }
    if (req.method === 'GET' && (r = m(/^\/v2\/payments\/captures\/([A-Z0-9]+)$/))) {
      const e = state.captures.get(r[1]);
      if (!e) throw notFound();
      return [200, publicCapture(req, e.capture)];
    }
    if (req.method === 'POST' && (r = m(/^\/v2\/payments\/captures\/([A-Z0-9]+)\/refund$/))) {
      const body = await readJson(req);
      const e = state.captures.get(r[1]);
      if (!e) throw notFound();
      return idempotent(req, 'refunds', () => refundCapture(req, e, body));
    }
    if (req.method === 'GET' && (r = m(/^\/v2\/payments\/refunds\/([A-Z0-9]+)$/))) {
      const e = state.refunds.get(r[1]);
      if (!e) throw notFound();
      return [200, publicRefund(req, e.refund)];
    }
    if (req.method === 'POST' && path === '/v1/notifications/verify-webhook-signature') {
      return [200, verifySignature(await readJson(req))];
    }
    if (req.method === 'GET' && path === '/v1/notifications/webhooks-events') return [200, listEvents(req, url)];
    if (req.method === 'GET' && path === '/v1/reporting/transactions') return [200, searchTransactions(url)];
    if (req.method === 'GET' && path === '/v1/customer/disputes') {
      // 列表只实现按收款号过滤（对账用它找 T1106 / T0114 所属的争议）
      const capture = url.searchParams.get('disputed_transaction_id');
      const items = [...state.disputes.values()]
        .filter((d) => !capture || d.disputed_transactions[0].seller_transaction_id === capture)
        .map((d) => publicDispute(req, d));
      return [200, { items, links: [{ href: `${apiBase(req)}/v1/customer/disputes`, rel: 'self', method: 'GET' }] }];
    }
    if (req.method === 'GET' && (r = m(/^\/v1\/customer\/disputes\/([A-Z0-9-]+)$/))) {
      const d = state.disputes.get(r[1]);
      if (!d) throw notFound();
      return [200, publicDispute(req, d)];
    }
    if (req.method === 'POST' && (r = m(/^\/v1\/customer\/disputes\/([A-Z0-9-]+)\/accept-claim$/))) {
      await readRaw(req);
      const d = state.disputes.get(r[1]);
      if (!d) throw notFound();
      if (d.status === 'RESOLVED') throw unprocessable('DISPUTE_ALREADY_RESOLVED', 'The dispute has already been resolved.');
      advanceDispute(req, d, new URLSearchParams('outcome=ACCEPTED'));
      emitInBackground(req, 'CUSTOMER.DISPUTE.RESOLVED', 'dispute', publicDispute(req, d), `Dispute ${d.dispute_id} resolved`);
      return [200, { links: [{ href: `${apiBase(req)}/v1/customer/disputes/${d.dispute_id}`, rel: 'self', method: 'GET' }] }];
    }
    if (req.method === 'POST' && (r = m(/^\/v1\/customer\/disputes\/([A-Z0-9-]+)\/provide-evidence$/))) {
      // 官方为 multipart/form-data（input JSON + 文件）；mock 只记录收到了一次证据，不解析文件
      const raw = await readRaw(req);
      const d = state.disputes.get(r[1]);
      if (!d) throw notFound();
      if (d.status === 'RESOLVED') throw unprocessable('DISPUTE_ALREADY_RESOLVED', 'The dispute has already been resolved.');
      if (raw.length === 0) throw badRequest('MISSING_REQUIRED_PARAMETER', 'input is required.', '/input');
      d.evidences.push({ evidence_type: 'OTHER', date: iso(), bytes: raw.length });
      d.status = 'UNDER_REVIEW';
      d.update_time = iso();
      emitInBackground(req, 'CUSTOMER.DISPUTE.UPDATED', 'dispute', publicDispute(req, d), `Dispute ${d.dispute_id} updated`);
      return [200, { links: [{ href: `${apiBase(req)}/v1/customer/disputes/${d.dispute_id}`, rel: 'self', method: 'GET' }] }];
    }

    throw notFound();
  }

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    let status;
    let payload;
    let type = 'application/json';
    try {
      [status, payload, type = 'application/json'] = await route(req, url);
    } catch (e) {
      if (e instanceof ApiError) {
        status = e.status;
        payload = { name: e.name, message: e.message, debug_id: randomBytes(7).toString('hex'), details: e.details, links: [] };
      } else {
        status = 500;
        payload = { name: 'INTERNAL_SERVER_ERROR', message: 'An internal server error has occurred.', debug_id: randomBytes(7).toString('hex'), details: [] };
        cfg.log(`error ${req.method} ${url.pathname}: ${e?.stack || e}`);
      }
    }
    const body = Buffer.isBuffer(payload) ? payload : Buffer.from(JSON.stringify(payload), 'utf8');
    const headers = { 'Content-Type': type, 'Content-Length': body.length, 'Paypal-Debug-Id': randomBytes(7).toString('hex') };
    res.writeHead(status, headers);
    res.end(body);
    if (req.method !== 'GET' && req.method !== 'HEAD') markDirty();
    if (url.pathname !== '/_mock/health') cfg.log(`${req.method} ${url.pathname} ${status}`);
  });

  const close = () =>
    new Promise((resolve) => {
      flush();
      server.close(() => resolve());
      server.closeAllConnections?.();
    });

  return { server, state, config: cfg, publicKeyPem, close, flush };
}

// 作为入口运行时监听端口（测试里 import 后自行 listen(0)）
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.PORT || 12113);
  const { server, config, close } = createMockServer();
  server.listen(port, '0.0.0.0', () => {
    console.log(`paypal-mock listening on :${port} webhook=${config.webhookUrl || '(none)'} webhook_id=${config.webhookId} state=${config.stateFile || '(memory)'}`);
  });
  for (const sig of ['SIGTERM', 'SIGINT']) {
    process.on(sig, () => {
      close().then(() => process.exit(0));
      setTimeout(() => process.exit(0), 2000).unref();
    });
  }
}
