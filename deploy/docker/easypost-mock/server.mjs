// EasyPost v2 本地模拟服务（开发期没有 EasyPost key，仿 stripe-mock 的做法；迭代 3 用户决定 #1）。
// 只用 Node 22 标准库，状态存内存（重启即清空）。接口清单、可预测失败与环境变量见同目录 README.md。
//
// 与官方的对应：对象字段与 id 前缀（adr_ / prcl_ / shp_ / rate_ / pl_ / trk_ / evt_ / rfnd_ / ca_）、金额为字符串、
// 错误体 {"error":{"code","message","errors":[]}}、webhook Event 对象与 X-Hmac-Signature 签名
// （HMAC-SHA256(NFKD(webhook_secret), 原始请求体)，头值 "hmac-sha256-hex=<hex>"，与官方 SDK 的 validate_webhook 一致）。
// /_mock/* 是模拟服务自己的控制接口，不是 EasyPost 官方接口。
//
// 日志不打印请求体与地址（姓名、电话、地址是个人信息），只打印方法、路径与状态码。

import http from 'node:http';
import { createHmac, randomBytes } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const TRACKER_STATUSES = [
  'pre_transit',
  'in_transit',
  'out_for_delivery',
  'available_for_pickup',
  'delivered',
  'return_to_sender',
  'failure',
  'error',
  'cancelled',
  'unknown',
];

// 状态 → [status_detail, message]（轨迹明细的文字仿 EasyPost 测试轨迹）
const STATUS_TEXT = {
  pre_transit: ['status_update', 'Pre-Shipment information received'],
  in_transit: ['arrived_at_facility', 'Arrived at USPS Regional Origin Facility'],
  out_for_delivery: ['out_for_delivery', 'Out for Delivery'],
  available_for_pickup: ['available_for_pickup', 'Available for Pickup'],
  delivered: ['arrived_at_destination', 'Delivered, In/At Mailbox'],
  return_to_sender: ['return', 'Delivery Attempted - Returning to Sender'],
  failure: ['delivery_exception', 'Delivery Exception - Unable to Deliver'],
  error: ['unknown', 'Tracking Error'],
  cancelled: ['cancelled', 'Label Cancelled'],
  unknown: ['unknown', 'Status Not Available'],
};

// EasyPost 测试模式的固定测试运单号：EZ1000000001 … EZ7000000007
const TEST_CODES = {
  EZ1000000001: 'pre_transit',
  EZ2000000002: 'in_transit',
  EZ3000000003: 'out_for_delivery',
  EZ4000000004: 'delivered',
  EZ5000000005: 'return_to_sender',
  EZ6000000006: 'failure',
  EZ7000000007: 'unknown',
};

// 承运商服务：费率（美分）= base + perLb × 计费磅数（向上取整），按重量确定，测试可断言具体金额
const SERVICES = [
  { carrier: 'USPS', service: 'GroundAdvantage', base: 450, perLb: 60, days: 3, maxOz: 1120 },
  { carrier: 'USPS', service: 'Priority', base: 850, perLb: 110, days: 2, maxOz: 1120 },
  { carrier: 'UPS', service: 'Ground', base: 1100, perLb: 35, days: 4, maxOz: 2400 },
];
const CARRIER_ACCOUNTS = { USPS: 'ca_' + 'a'.repeat(32), UPS: 'ca_' + 'b'.repeat(32) };

// 可预测失败（README 同步列出）
const FAIL = {
  ADDRESS_NOT_FOUND_ZIP: '00000', // 地址校验失败（verify 返回 200 + success:false；verify_strict 返回 422）
  SHIPMENT_INVALID_ZIP: '00422', // 创建 shipment 422 SHIPMENT.INVALID
  BUY_POSTAGE_FAILURE_ZIP: '00666', // 购买面单 422 SHIPMENT.POSTAGE.FAILURE
  BUY_POSTAGE_FAILURE_OZ: 666, // 包裹重量恰为 666 oz 时购买面单 422 SHIPMENT.POSTAGE.FAILURE
  BUY_PAYMENT_REQUIRED_ZIP: '00402', // 购买面单 402 PAYMENT_REQUIRED（钱包余额不足）
};

const WEBHOOK_TIMEOUT_MS = 7000; // EasyPost 要求 7 秒内响应

function newId(prefix) {
  return `${prefix}_${randomBytes(16).toString('hex')}`;
}

function isoSeconds(ms) {
  return new Date(ms).toISOString().replace(/\.\d{3}Z$/, 'Z');
}

function cents(n) {
  return (Math.round(n) / 100).toFixed(2);
}

class ApiError extends Error {
  constructor(status, code, message, errors = []) {
    super(message);
    this.status = status;
    this.code = code;
    this.errors = errors;
  }
}

/** EasyPost webhook 签名：HMAC-SHA256，密钥为 NFKD 规范化后的 webhook_secret（UTF-8），对原始请求体签名。 */
export function signWebhook(secret, body) {
  const key = Buffer.from(String(secret).normalize('NFKD'), 'utf8');
  return 'hmac-sha256-hex=' + createHmac('sha256', key).update(body).digest('hex');
}

/** 解析 application/x-www-form-urlencoded 的方括号嵌套写法（shipment[to_address][zip]=…、verify[]=delivery）。 */
function parseForm(text) {
  const out = {};
  for (const [rawKey, value] of new URLSearchParams(text)) {
    const head = rawKey.split('[')[0];
    const tokens = [head, ...[...rawKey.matchAll(/\[([^\]]*)\]/g)].map((x) => x[1])];
    let cur = out;
    for (let i = 0; i < tokens.length; i++) {
      const k = tokens[i];
      const last = i === tokens.length - 1;
      if (last) {
        if (Array.isArray(cur)) cur.push(value);
        else cur[k] = value;
        break;
      }
      const wantArray = tokens[i + 1] === '';
      const slot = Array.isArray(cur) ? null : cur[k];
      if (wantArray) {
        if (!Array.isArray(slot)) cur[k] = [];
        cur = cur[k];
        i++; // 跳过 '' 标记
        if (i === tokens.length - 1) {
          cur.push(value);
          break;
        }
      } else {
        if (typeof slot !== 'object' || slot === null) cur[k] = {};
        cur = cur[k];
      }
    }
  }
  return out;
}

function truthy(v) {
  return v === true || v === 'true' || v === '1' || v === 1;
}

function weightOz(parcel) {
  const w = Number(parcel?.weight);
  return Number.isFinite(w) ? w : NaN;
}

export function createMockServer(options = {}) {
  const cfg = {
    webhookUrl: options.webhookUrl ?? process.env.EASYPOST_MOCK_WEBHOOK_URL ?? '',
    webhookSecret: options.webhookSecret ?? process.env.EASYPOST_MOCK_WEBHOOK_SECRET ?? '',
    autoAdvanceSeconds: Number(options.autoAdvanceSeconds ?? process.env.EASYPOST_MOCK_AUTO_ADVANCE_SECONDS ?? 0) || 0,
    publicBaseUrl: (options.publicBaseUrl ?? process.env.EASYPOST_MOCK_PUBLIC_BASE_URL ?? '').replace(/\/+$/, ''),
    log: options.log ?? ((line) => console.log(line)),
  };

  const state = {
    addresses: new Map(),
    shipments: new Map(),
    trackers: new Map(),
    trackerByCode: new Map(),
    labels: new Map(), // postage_label id → shipment id
    refunds: new Map(),
    deliveries: [], // 最近的 webhook 投递结果（/_mock/webhooks）
    timers: new Set(),
    seq: 0,
  };

  // ---------- 对象构造 ----------

  function buildAddress(input = {}, { verify = [] } = {}) {
    const now = isoSeconds(Date.now());
    const a = {
      id: newId('adr'),
      object: 'Address',
      created_at: now,
      updated_at: now,
      name: input.name ?? null,
      company: input.company ?? null,
      street1: input.street1 ?? null,
      street2: input.street2 ?? null,
      city: input.city ?? null,
      state: input.state ?? null,
      zip: input.zip != null ? String(input.zip) : null,
      country: input.country ?? 'US',
      phone: input.phone ?? null,
      email: input.email ?? null,
      mode: 'test',
      carrier_facility: null,
      residential: input.company ? false : true,
      federal_tax_id: null,
      state_tax_id: null,
      verifications: {},
    };
    const kinds = new Set(verify);
    if (kinds.size > 0) {
      const ok = a.zip !== FAIL.ADDRESS_NOT_FOUND_ZIP && !!a.street1;
      const result = ok
        ? { success: true, errors: [], details: { latitude: 37.7749, longitude: -122.4194, time_zone: 'America/Los_Angeles' } }
        : {
            success: false,
            errors: [
              a.street1
                ? { code: 'E.ADDRESS.NOT_FOUND', field: 'address', message: 'Address not found', suggestion: null }
                : { code: 'E.STREET.MISSING', field: 'street1', message: 'Street is missing', suggestion: null },
            ],
            details: null,
          };
      if (ok) {
        // 与真实 EasyPost 一样返回标准化（大写）后的地址
        for (const f of ['street1', 'street2', 'city', 'state']) if (a[f]) a[f] = String(a[f]).toUpperCase();
      }
      for (const k of kinds) a.verifications[k] = result;
    }
    state.addresses.set(a.id, a);
    return a;
  }

  function verifyKinds(src, address) {
    const raw = src.verify ?? address?.verify;
    const strictRaw = src.verify_strict ?? address?.verify_strict;
    const norm = (v) => (v == null ? [] : truthy(v) ? ['delivery'] : Array.isArray(v) ? v.map(String) : typeof v === 'string' ? [v] : []);
    return { verify: norm(raw), strict: norm(strictRaw) };
  }

  function buildRates(shipmentId, oz, createdAt) {
    const lb = Math.max(1, Math.ceil(oz / 16));
    return SERVICES.filter((s) => oz <= s.maxOz).map((s) => {
      const amount = s.base + s.perLb * lb;
      return {
        id: newId('rate'),
        object: 'Rate',
        created_at: createdAt,
        updated_at: createdAt,
        mode: 'test',
        service: s.service,
        carrier: s.carrier,
        rate: cents(amount),
        currency: 'USD',
        retail_rate: cents(amount * 1.15),
        retail_currency: 'USD',
        list_rate: cents(amount * 1.1),
        list_currency: 'USD',
        billing_type: 'easypost',
        delivery_days: s.days,
        delivery_date: null,
        delivery_date_guaranteed: false,
        est_delivery_days: s.days,
        shipment_id: shipmentId,
        carrier_account_id: CARRIER_ACCOUNTS[s.carrier],
      };
    });
  }

  function trackingCodeFor(carrier) {
    state.seq += 1;
    const n = String(Date.now() % 1e10).padStart(10, '0') + String(state.seq).padStart(8, '0');
    return carrier === 'UPS' ? `1ZMOCK${n.slice(-12)}` : `9400${n.padStart(18, '0').slice(-18)}`;
  }

  function guessCarrier(code) {
    return /^1Z/i.test(code) ? 'UPS' : 'USPS';
  }

  // 到达目的地附近的状态：轨迹地点取 Shipment 的实际目的地（tracker._dest），其余在始发地
  const DEST_STATUSES = new Set(['out_for_delivery', 'available_for_pickup', 'delivered']);

  function trackingDetail(status, ms, tracker, override = {}) {
    const detail = override.statusDetail || STATUS_TEXT[status][0];
    const message = override.message || STATUS_TEXT[status][1];
    const dest = tracker._dest && DEST_STATUSES.has(status) ? tracker._dest : null;
    return {
      object: 'TrackingDetail',
      message,
      description: message,
      status,
      status_detail: detail,
      datetime: isoSeconds(ms),
      source: tracker.carrier,
      carrier_code: null,
      tracking_location: dest
        ? { object: 'TrackingLocation', city: dest.city, state: dest.state, country: 'US', zip: dest.zip }
        : { object: 'TrackingLocation', city: 'SAN FRANCISCO', state: 'CA', country: 'US', zip: '94107' },
    };
  }

  function publicBase(req) {
    return cfg.publicBaseUrl || `http://${req.headers.host}`;
  }

  function createTracker(code, carrier, shipmentId, base, initialStatus = 'pre_transit') {
    const now = Date.now();
    const t = {
      id: newId('trk'),
      object: 'Tracker',
      mode: 'test',
      tracking_code: code,
      status: initialStatus,
      status_detail: STATUS_TEXT[initialStatus][0],
      created_at: isoSeconds(now),
      updated_at: isoSeconds(now),
      signed_by: null,
      weight: null,
      est_delivery_date: isoSeconds(now + 3 * 86400000),
      shipment_id: shipmentId,
      carrier,
      tracking_details: [],
      carrier_detail: {
        object: 'CarrierDetail',
        service: null,
        container_type: null,
        est_delivery_date_local: null,
        est_delivery_time_local: null,
        origin_location: 'SAN FRANCISCO CA, 94107',
        destination_location: null,
      },
      public_url: `${base}/_mock/trackers/${encodeURIComponent(code)}`,
      fees: [],
      finalized: false,
      is_return: false,
    };
    t.tracking_details.push(trackingDetail(initialStatus, now, t));
    t._lastMs = now;
    if (initialStatus === 'delivered') t.signed_by = 'MOCK RECIPIENT';
    state.trackers.set(t.id, t);
    state.trackerByCode.set(code, t.id);
    return t;
  }

  function publicTracker(t) {
    // 下划线开头的是内部字段，不输出
    return Object.fromEntries(Object.entries(t).filter(([k]) => !k.startsWith('_')));
  }

  function publicShipment(s) {
    const out = Object.fromEntries(Object.entries(s).filter(([k]) => !k.startsWith('_')));
    out.tracker = s._trackerId ? publicTracker(state.trackers.get(s._trackerId)) : null;
    return out;
  }

  /** 推进轨迹：追加一条明细，datetime 严格递增（同一秒连推加 1 秒，避免下游按 event_time 去重时吞掉）。 */
  function advanceTracker(t, status, override = {}) {
    const previous = t.status;
    const ms = Math.max(Date.now(), t._lastMs + 1000);
    t._lastMs = ms;
    t.status = status;
    t.status_detail = override.statusDetail || STATUS_TEXT[status][0];
    t.updated_at = isoSeconds(ms);
    t.tracking_details.push(trackingDetail(status, ms, t, override));
    if (status === 'delivered') {
      t.signed_by = 'MOCK RECIPIENT';
      t.finalized = true;
    }
    if (status === 'return_to_sender') t.finalized = true;
    return previous;
  }

  // ---------- webhook ----------

  async function deliver(description, result, previousAttributes = {}) {
    if (!cfg.webhookUrl) return { delivered: false, reason: 'EASYPOST_MOCK_WEBHOOK_URL not set' };
    const now = isoSeconds(Date.now());
    const event = {
      id: newId('evt'),
      object: 'Event',
      mode: 'test',
      description,
      previous_attributes: previousAttributes,
      pending_urls: [cfg.webhookUrl],
      completed_urls: [],
      created_at: now,
      updated_at: now,
      user_id: 'user_' + '0'.repeat(32),
      status: 'pending',
      result,
    };
    // 只序列化一次：签名与发送的是同一份字节
    const body = Buffer.from(JSON.stringify(event), 'utf8');
    const headers = { 'Content-Type': 'application/json', 'User-Agent': 'EasyPost WebHook Agent 1.0 (mock)' };
    if (cfg.webhookSecret) headers['X-Hmac-Signature'] = signWebhook(cfg.webhookSecret, body);
    const record = { event_id: event.id, description, url: cfg.webhookUrl, at: now };
    try {
      const res = await fetch(cfg.webhookUrl, {
        method: 'POST',
        headers,
        body,
        signal: AbortSignal.timeout(WEBHOOK_TIMEOUT_MS),
      });
      await res.arrayBuffer().catch(() => {});
      record.status_code = res.status;
      record.delivered = res.ok;
    } catch (e) {
      record.delivered = false;
      record.error = e?.cause?.code || e?.name || String(e);
    }
    state.deliveries.push(record);
    if (state.deliveries.length > 50) state.deliveries.shift();
    cfg.log(`webhook ${description} ${event.id} -> ${record.status_code ?? record.error}`);
    return record;
  }

  function deliverInBackground(description, result, previous) {
    deliver(description, result, previous).catch(() => {});
  }

  function scheduleAutoAdvance(t, shipment) {
    if (cfg.autoAdvanceSeconds <= 0) return;
    const steps = ['in_transit', 'delivered'];
    steps.forEach((status, i) => {
      const timer = setTimeout(() => {
        state.timers.delete(timer);
        if (shipment && shipment.refund_status) return; // 已申请作废的面单不再推进
        if (t.finalized) return;
        const prev = advanceTracker(t, status);
        deliverInBackground('tracker.updated', publicTracker(t), { status: prev });
      }, cfg.autoAdvanceSeconds * 1000 * (i + 1));
      timer.unref();
      state.timers.add(timer);
    });
  }

  // ---------- 面单 PDF ----------

  function pdfEscape(s) {
    return String(s ?? '')
      .replace(/[^\x20-\x7e]/g, '?')
      .replace(/\\/g, '\\\\')
      .replace(/\(/g, '\\(')
      .replace(/\)/g, '\\)');
  }

  function addressLines(a) {
    if (!a) return [];
    return [a.name || a.company || '', [a.street1, a.street2].filter(Boolean).join(' '), [a.city, a.state, a.zip].filter(Boolean).join(' ')].filter(Boolean);
  }

  function buildLabelPdf(s) {
    // 退货面单：EasyPost 对调收发件人（请求里地址与原发货单相同）；此处只在面单上体现对调
    const shipFrom = s.is_return ? s.to_address : s.from_address;
    const shipTo = s.is_return ? s.from_address : s.to_address;
    const lines = [
      [16, 'EASYPOST MOCK - NOT A REAL LABEL'],
      [12, `${s.selected_rate.carrier} ${s.selected_rate.service}${s.is_return ? ' (RETURN)' : ''}`],
      [10, 'FROM:'],
      ...addressLines(shipFrom).map((l) => [10, l]),
      [10, 'SHIP TO:'],
      ...addressLines(shipTo).map((l) => [12, l]),
      [10, 'TRACKING #:'],
      [14, s.tracking_code],
      [8, `shipment ${s.id}`],
    ];
    let y = 400;
    const ops = ['BT'];
    for (const [size, text] of lines) {
      ops.push(`/F1 ${size} Tf 1 0 0 1 18 ${y} Tm (${pdfEscape(text)}) Tj`);
      y -= size + 10;
    }
    ops.push('ET');
    const content = ops.join('\n');
    const objects = [
      '<< /Type /Catalog /Pages 2 0 R >>',
      '<< /Type /Pages /Kids [3 0 R] /Count 1 >>',
      '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 288 432] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>',
      `<< /Length ${Buffer.byteLength(content, 'latin1')} >>\nstream\n${content}\nendstream`,
      '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>',
    ];
    let pdf = '%PDF-1.4\n';
    const offsets = [];
    objects.forEach((o, i) => {
      offsets.push(Buffer.byteLength(pdf, 'latin1'));
      pdf += `${i + 1} 0 obj\n${o}\nendobj\n`;
    });
    const xref = Buffer.byteLength(pdf, 'latin1');
    pdf += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n`;
    for (const off of offsets) pdf += `${String(off).padStart(10, '0')} 00000 n \n`;
    pdf += `trailer\n<< /Size ${objects.length + 1} /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
    return Buffer.from(pdf, 'latin1');
  }

  // ---------- 业务处理 ----------

  function createShipment(src, req) {
    const p = src.shipment ?? src;
    if (!p.to_address || !p.from_address) {
      throw new ApiError(422, 'SHIPMENT.INVALID', 'Not enough information to create the Shipment.', [
        { field: !p.to_address ? 'to_address' : 'from_address', message: 'cannot be blank' },
      ]);
    }
    const oz = weightOz(p.parcel);
    if (!(oz > 0)) {
      throw new ApiError(422, 'PARCEL.PARAMETERS.INVALID', 'Required Parcel parameters missing or invalid.', [
        { field: 'weight', message: 'must be greater than 0' },
      ]);
    }
    if (String(p.to_address.zip ?? '') === FAIL.SHIPMENT_INVALID_ZIP) {
      throw new ApiError(422, 'SHIPMENT.INVALID', 'Not enough information to create the Shipment.', [
        { field: 'to_address.zip', message: 'mock: zip 00422 always fails shipment creation' },
      ]);
    }
    const now = Date.now();
    const id = newId('shp');
    const parcel = {
      id: newId('prcl'),
      object: 'Parcel',
      mode: 'test',
      length: p.parcel.length != null ? Number(p.parcel.length) : null,
      width: p.parcel.width != null ? Number(p.parcel.width) : null,
      height: p.parcel.height != null ? Number(p.parcel.height) : null,
      predefined_package: p.parcel.predefined_package ?? null,
      weight: oz,
      created_at: isoSeconds(now),
      updated_at: isoSeconds(now),
    };
    const rates = buildRates(id, oz, isoSeconds(now));
    const messages = [];
    if (oz > 1120) messages.push({ carrier: 'USPS', carrier_account_id: CARRIER_ACCOUNTS.USPS, type: 'rate_error', message: 'Weight exceeds 70 lbs.' });
    if (oz > 2400) messages.push({ carrier: 'UPS', carrier_account_id: CARRIER_ACCOUNTS.UPS, type: 'rate_error', message: 'Weight exceeds 150 lbs.' });
    const toAddr = buildAddress(p.to_address);
    const fromAddr = buildAddress(p.from_address);
    const s = {
      id,
      object: 'Shipment',
      mode: 'test',
      created_at: isoSeconds(now),
      updated_at: isoSeconds(now),
      reference: p.reference ?? null,
      status: 'unknown',
      is_return: truthy(p.is_return),
      to_address: toAddr,
      from_address: fromAddr,
      return_address: p.return_address ? buildAddress(p.return_address) : fromAddr,
      buyer_address: toAddr,
      parcel,
      customs_info: null,
      insurance: null,
      options: { currency: 'USD', label_format: 'PDF', ...(p.options ?? {}) },
      rates,
      selected_rate: null,
      postage_label: null,
      tracking_code: null,
      refund_status: null,
      batch_id: null,
      batch_status: null,
      batch_message: null,
      scan_form: null,
      usps_zone: 4,
      messages,
      forms: [],
      fees: [],
      _trackerId: null,
    };
    state.shipments.set(id, s);
    // one-call buy：创建时指定 carrier + service 则直接购买
    if (p.carrier && p.service) {
      const rate = rates.find((r) => r.carrier === p.carrier && r.service === p.service);
      if (!rate) throw new ApiError(422, 'SHIPMENT.MISSING_RATE', 'A valid Rate is required to purchase.');
      buyShipment(s, { rate: { id: rate.id } }, req);
    }
    return s;
  }

  function buyShipment(s, src, req) {
    if (s.postage_label) throw new ApiError(422, 'SHIPMENT.POSTAGE.EXISTS', 'Postage already exists for this shipment.');
    const rateId = src.rate?.id ?? src.rate;
    const rate = s.rates.find((r) => r.id === rateId);
    if (!rate) throw new ApiError(422, 'SHIPMENT.MISSING_RATE', 'A valid Rate is required to purchase.', [{ field: 'rate', message: 'not found on this shipment' }]);
    const zip = String(s.to_address.zip ?? '');
    if (zip === FAIL.BUY_PAYMENT_REQUIRED_ZIP) {
      throw new ApiError(402, 'PAYMENT_REQUIRED', 'Insufficient funds. Please add funds to your account.');
    }
    if (zip === FAIL.BUY_POSTAGE_FAILURE_ZIP || s.parcel.weight === FAIL.BUY_POSTAGE_FAILURE_OZ) {
      throw new ApiError(422, 'SHIPMENT.POSTAGE.FAILURE', 'Unable to generate the label. Please try again.');
    }
    const now = Date.now();
    const base = publicBase(req);
    const code = trackingCodeFor(rate.carrier);
    const labelId = newId('pl');
    s.selected_rate = rate;
    s.tracking_code = code;
    s.status = 'unknown';
    s.updated_at = isoSeconds(now);
    s.postage_label = {
      id: labelId,
      object: 'PostageLabel',
      created_at: isoSeconds(now),
      updated_at: isoSeconds(now),
      date_advance: 0,
      integrated_form: 'none',
      label_date: isoSeconds(now),
      label_resolution: 300,
      label_size: '4x6',
      label_type: 'default',
      label_file_type: 'application/pdf',
      label_url: `${base}/labels/${labelId}.pdf`,
      label_pdf_url: `${base}/labels/${labelId}.pdf`,
      label_zpl_url: null,
      label_epl2_url: null,
      label_file: null,
    };
    if (src.insurance != null) s.insurance = String(src.insurance);
    s.fees = [
      { object: 'Fee', type: 'LabelFee', amount: '0.00000', charged: true, refunded: false },
      { object: 'Fee', type: 'PostageFee', amount: rate.rate, charged: true, refunded: false },
    ];
    state.labels.set(labelId, s.id);
    const t = createTracker(code, rate.carrier, s.id, base);
    t.is_return = s.is_return;
    // 实际目的地：退货面单收发件人对调（请求原样的 from_address 才是收件方）
    const destAddr = s.is_return ? s.from_address : s.to_address;
    t._dest = {
      city: destAddr.city ? String(destAddr.city).toUpperCase() : null,
      state: destAddr.state ? String(destAddr.state).toUpperCase() : null,
      zip: destAddr.zip != null ? String(destAddr.zip) : null,
    };
    t.carrier_detail.service = rate.service;
    s._trackerId = t.id;
    deliverInBackground('tracker.created', publicTracker(t), {});
    scheduleAutoAdvance(t, s);
    return s;
  }

  function refundShipment(s) {
    if (!s.postage_label) throw new ApiError(422, 'SHIPMENT.POSTAGE.REQUIRED', 'Purchased postage is required for this operation.');
    if (s.refund_status) throw new ApiError(422, 'SHIPMENT.REFUND.UNAVAILABLE', 'A refund has already been requested for this shipment.');
    const t = state.trackers.get(s._trackerId);
    // 承运商已扫描（轨迹越过 pre_transit）的面单不能作废：EasyPost 以 refund_status = rejected 表示
    s.refund_status = t && !['pre_transit', 'unknown'].includes(t.status) ? 'rejected' : 'submitted';
    s.updated_at = isoSeconds(Date.now());
    return s;
  }

  // ---------- 路由 ----------

  function authorized(req) {
    const h = req.headers.authorization || '';
    if (h.startsWith('Basic ')) {
      const decoded = Buffer.from(h.slice(6), 'base64').toString('utf8');
      const user = decoded.split(':')[0];
      return user.length > 0;
    }
    if (h.startsWith('Bearer ')) return h.slice(7).trim().length > 0;
    return false;
  }

  async function readBody(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const text = Buffer.concat(chunks).toString('utf8');
    if (!text) return {};
    const type = req.headers['content-type'] || '';
    if (type.includes('application/x-www-form-urlencoded')) return parseForm(text);
    try {
      return JSON.parse(text);
    } catch {
      throw new ApiError(400, 'BAD_REQUEST', 'The request body could not be parsed as JSON.');
    }
  }

  function getOr404(map, id, code = 'NOT_FOUND') {
    const v = map.get(id);
    if (!v) throw new ApiError(404, code, 'The requested resource could not be found.');
    return v;
  }

  async function route(req, url) {
    const path = url.pathname;
    const m = (re) => path.match(re);
    let r;

    // ---- 模拟控制接口（无需鉴权） ----
    if (req.method === 'GET' && path === '/_mock/health') return [200, { status: 'ok' }];
    if (req.method === 'GET' && path === '/_mock/webhooks') return [200, { deliveries: state.deliveries }];
    if (req.method === 'GET' && (r = m(/^\/_mock\/trackers\/([^/]+)$/))) {
      const id = state.trackerByCode.get(decodeURIComponent(r[1]));
      return [200, publicTracker(getOr404(state.trackers, id, 'TRACKER.NOT_FOUND'))];
    }
    if (req.method === 'POST' && (r = m(/^\/_mock\/trackers\/([^/]+)\/advance$/))) {
      const status = url.searchParams.get('status') || 'in_transit';
      if (!TRACKER_STATUSES.includes(status)) {
        throw new ApiError(400, 'BAD_REQUEST', `status must be one of ${TRACKER_STATUSES.join(', ')}`);
      }
      // 可选：status_detail（小写字母与下划线，如 address_correction / refused / return）与 message（承运商文字，≤ 512 字），
      // 用于模拟退回发件人等轨迹的具体原因；不传时用 STATUS_TEXT 的默认值
      const statusDetail = url.searchParams.get('status_detail') || undefined;
      const message = url.searchParams.get('message') || undefined;
      if (statusDetail !== undefined && !/^[a-z_]{1,64}$/.test(statusDetail)) {
        throw new ApiError(400, 'BAD_REQUEST', 'status_detail must be 1-64 lowercase letters or underscores');
      }
      if (message !== undefined && message.length > 512) {
        throw new ApiError(400, 'BAD_REQUEST', 'message must be at most 512 characters');
      }
      const id = state.trackerByCode.get(decodeURIComponent(r[1]));
      const t = getOr404(state.trackers, id, 'TRACKER.NOT_FOUND');
      const previous = advanceTracker(t, status, { statusDetail, message });
      const webhook = await deliver('tracker.updated', publicTracker(t), { status: previous });
      return [200, { tracker: publicTracker(t), webhook }];
    }
    if (req.method === 'POST' && (r = m(/^\/_mock\/shipments\/([^/]+)\/refund$/))) {
      const s = getOr404(state.shipments, r[1]);
      const status = url.searchParams.get('status') || 'refunded';
      if (!['refunded', 'rejected'].includes(status)) throw new ApiError(400, 'BAD_REQUEST', 'status must be refunded or rejected');
      if (!s.refund_status) throw new ApiError(422, 'SHIPMENT.REFUND.UNAVAILABLE', 'No refund has been requested for this shipment.');
      s.refund_status = status;
      s.updated_at = isoSeconds(Date.now());
      let webhook = { delivered: false, reason: 'no event for rejected refunds' };
      if (status === 'refunded') {
        const refund = {
          id: newId('rfnd'),
          object: 'Refund',
          created_at: s.updated_at,
          updated_at: s.updated_at,
          tracking_code: s.tracking_code,
          confirmation_number: null,
          status: 'refunded',
          carrier: s.selected_rate.carrier,
          shipment_id: s.id,
        };
        state.refunds.set(refund.id, refund);
        webhook = await deliver('refund.successful', refund, { status: 'submitted' });
      }
      return [200, { shipment: publicShipment(s), webhook }];
    }

    // ---- 面单文件（与真实 label_url 一样无需鉴权） ----
    if (req.method === 'GET' && (r = m(/^\/labels\/(pl_[0-9a-f]+)\.pdf$/))) {
      const s = getOr404(state.shipments, state.labels.get(r[1]));
      return [200, buildLabelPdf(s), 'application/pdf'];
    }

    // ---- EasyPost v2 ----
    if (!path.startsWith('/v2/')) throw new ApiError(404, 'NOT_FOUND', 'The requested resource could not be found.');
    if (!authorized(req)) {
      throw new ApiError(401, 'UNAUTHORIZED', 'The API key is missing or invalid. Use HTTP Basic auth with your API key as the username.');
    }

    if (req.method === 'POST' && (path === '/v2/addresses' || path === '/v2/addresses/create_and_verify')) {
      const body = await readBody(req);
      const input = body.address ?? body;
      const andVerify = path.endsWith('create_and_verify');
      const kinds = verifyKinds(body, input);
      if (andVerify && kinds.strict.length === 0) kinds.strict = ['delivery'];
      const a = buildAddress(input, { verify: [...new Set([...kinds.verify, ...kinds.strict])] });
      const failedStrict = kinds.strict.find((k) => a.verifications[k] && !a.verifications[k].success);
      if (failedStrict) {
        throw new ApiError(422, 'ADDRESS.VERIFY.FAILURE', 'Unable to verify address.', a.verifications[failedStrict].errors);
      }
      return andVerify ? [200, { address: a }] : [201, a];
    }
    if (req.method === 'GET' && (r = m(/^\/v2\/addresses\/([^/]+)$/))) return [200, getOr404(state.addresses, r[1])];

    if (req.method === 'POST' && path === '/v2/shipments') {
      const s = createShipment(await readBody(req), req);
      return [201, publicShipment(s)];
    }
    if (req.method === 'GET' && (r = m(/^\/v2\/shipments\/([^/]+)$/))) return [200, publicShipment(getOr404(state.shipments, r[1]))];
    if (req.method === 'POST' && (r = m(/^\/v2\/shipments\/([^/]+)\/buy$/))) {
      const s = getOr404(state.shipments, r[1]);
      return [200, publicShipment(buyShipment(s, await readBody(req), req))];
    }
    if (req.method === 'POST' && (r = m(/^\/v2\/shipments\/([^/]+)\/refund$/))) {
      const s = getOr404(state.shipments, r[1]);
      await readBody(req);
      return [200, publicShipment(refundShipment(s))];
    }

    if (req.method === 'POST' && path === '/v2/trackers') {
      const body = await readBody(req);
      const p = body.tracker ?? body;
      const code = p.tracking_code ? String(p.tracking_code).trim() : '';
      if (!code) throw new ApiError(422, 'TRACKER.INVALID_PARAMS', 'Invalid parameters: tracking_code is required.', [{ field: 'tracking_code', message: 'cannot be blank' }]);
      const existing = state.trackerByCode.get(code);
      if (existing) return [200, publicTracker(state.trackers.get(existing))];
      const t = createTracker(code, p.carrier ? String(p.carrier).toUpperCase() : guessCarrier(code), null, publicBase(req), TEST_CODES[code] ?? 'pre_transit');
      deliverInBackground('tracker.created', publicTracker(t), {});
      return [201, publicTracker(t)];
    }
    if (req.method === 'GET' && (r = m(/^\/v2\/trackers\/([^/]+)$/))) {
      return [200, publicTracker(getOr404(state.trackers, r[1], 'TRACKER.NOT_FOUND'))];
    }

    throw new ApiError(404, 'NOT_FOUND', 'The requested resource could not be found.');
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
        payload = { error: { code: e.code, message: e.message, errors: e.errors } };
      } else {
        status = 500;
        payload = { error: { code: 'INTERNAL_SERVER_ERROR', message: 'Mock server error.', errors: [] } };
        cfg.log(`error ${req.method} ${url.pathname}: ${e?.stack || e}`);
      }
    }
    const body = Buffer.isBuffer(payload) ? payload : Buffer.from(JSON.stringify(payload), 'utf8');
    res.writeHead(status, { 'Content-Type': type, 'Content-Length': body.length });
    res.end(body);
    if (url.pathname !== '/_mock/health') cfg.log(`${req.method} ${url.pathname} ${status}`);
  });

  const close = () =>
    new Promise((resolve) => {
      for (const t of state.timers) clearTimeout(t);
      state.timers.clear();
      server.close(() => resolve());
      server.closeAllConnections?.();
    });

  return { server, state, config: cfg, close };
}

// 作为入口运行时监听端口（测试里 import 后自行 listen(0)）
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.PORT || 12112);
  const { server, config, close } = createMockServer();
  server.listen(port, '0.0.0.0', () => {
    console.log(
      `easypost-mock listening on :${port}` +
        ` webhook=${config.webhookUrl || '(none)'} signed=${config.webhookSecret ? 'yes' : 'no'}` +
        ` auto_advance=${config.autoAdvanceSeconds || 'off'}`,
    );
  });
  // 作为容器 1 号进程时 Node 不会默认响应 SIGTERM，显式处理以便 docker stop 立即退出
  for (const sig of ['SIGTERM', 'SIGINT']) {
    process.on(sig, () => {
      close().then(() => process.exit(0));
      setTimeout(() => process.exit(0), 2000).unref();
    });
  }
}
