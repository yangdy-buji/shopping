// CJdropshipping API 2.0 本地模拟服务（平台 SPI 计划 S5；CJ 沙箱账号到位前开发与验收用，仿 easypost-mock 的做法）。
// 只用 Node 22 标准库，状态存内存（重启即清空）。接口清单、控制端点与环境变量见同目录 README.md。
//
// 与官方的对应（CJ 文档 2026-11-19 核对；以沙箱实测为准）：基地址 /api2.0/v1，请求头 CJ-Access-Token，响应信封
// {code, result, message, data, requestId}（code 200 成功；错误多为 HTTP 200 + 错误码，限流为 HTTP 429 + 1600200）；
// 订单状态 CREATED → IN_CART → UNPAID → UNSHIPPED(PENDING / PROCESSING) → SHIPPED → DELIVERED，另有 CANCELLED、CLOSED；
// webhook 报文 {messageId, type, messageType, params}，请求头 sign = Base64(HMAC-SHA256(原始请求体, openId))。
// /_mock/* 是模拟服务自己的控制接口，不是 CJ 官方接口。
//
// 文档未写明、由本模拟服务约定的（接入包按它实现，沙箱复演时核对）：重复 orderNumber 返回 1603003 并在 data 回显已有订单；
// order/list 支持 orderNumber 过滤；ORDER 报文在订单 id 变化时带 originalOrderId；LOGISTIC 报文在换运单号时带 oldTrackingNumber。
//
// 日志与 /_mock/requests 不记收件人（姓名、电话、地址、邮箱），只记方法、路径、状态码与采购单号。

import http from 'node:http';
import { createHmac, randomBytes } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const API = '/api2.0/v1/';
const DAY_MS = 24 * 3600 * 1000;

/** CJ webhook 签名：Base64(HMAC-SHA256(原始请求体, openId))。 */
export function signWebhook(openId, body) {
  return createHmac('sha256', Buffer.from(String(openId), 'utf8')).update(body).digest('base64');
}

// 美国仓的演示货源（价格 USD）；库存可经 /_mock/stock/{vid} 改
const CATALOG = [
  {
    pid: 'CJP-LAMP-001',
    productNameEn: 'LED Desk Lamp',
    productSku: 'CJLAMP001',
    categoryId: 'CJC-HOME-LIGHT',
    entryCode: '9405400000',
    productProEnSet: ['ELECTRONIC'],
    productImageSet: ['https://cf.cjdropshipping.example/lamp-1.jpg', 'https://cf.cjdropshipping.example/lamp-2.jpg'],
    description: '<p>Adjustable LED desk lamp.</p>',
    variants: [
      { vid: 'CJV-LAMP-W', variantSku: 'CJLAMP001-W', variantKey: 'White', variantSellPrice: '6.40', variantWeight: 480, variantLength: 220, variantWidth: 140, variantHeight: 90 },
      { vid: 'CJV-LAMP-B', variantSku: 'CJLAMP001-B', variantKey: 'Black', variantSellPrice: '6.60', variantWeight: 480, variantLength: 220, variantWidth: 140, variantHeight: 90 },
    ],
  },
  {
    pid: 'CJP-MUG-002',
    productNameEn: 'Ceramic Coffee Mug 12oz',
    productSku: 'CJMUG002',
    categoryId: 'CJC-HOME-KITCHEN',
    entryCode: '6912004400',
    productProEnSet: [],
    productImageSet: ['https://cf.cjdropshipping.example/mug-1.jpg'],
    description: '<p>Ceramic mug.</p>',
    variants: [
      { vid: 'CJV-MUG-BLUE', variantSku: 'CJMUG002-BL', variantKey: 'Blue', variantSellPrice: '3.10', variantWeight: 360, variantLength: 120, variantWidth: 90, variantHeight: 100 },
    ],
  },
  {
    pid: 'CJP-SOCK-003',
    productNameEn: 'Cotton Crew Socks 3-Pack',
    productSku: 'CJSOCK003',
    categoryId: 'CJC-APPAREL',
    entryCode: '6115950000',
    productProEnSet: [],
    productImageSet: ['https://cf.cjdropshipping.example/sock-1.jpg'],
    description: '<p>Socks.</p>',
    variants: [
      { vid: 'CJV-SOCK-M', variantSku: 'CJSOCK003-M', variantKey: 'M', variantSellPrice: '2.20', variantWeight: 120, variantLength: 200, variantWidth: 100, variantHeight: 30 },
    ],
  },
];

const LOGISTICS = [
  { logisticName: 'USPS+', logisticAging: '2-5', base: 4.6, perKg: 2.0 },
  { logisticName: 'CJPacket US', logisticAging: '3-7', base: 3.2, perKg: 1.5 },
  { logisticName: 'CJPacket Slow', logisticAging: '12-20', base: 1.9, perKg: 1.0 },
];

const ADVANCE = ['UNPAID', 'UNSHIPPED:PENDING', 'UNSHIPPED:PROCESSING', 'SHIPPED', 'DELIVERED'];

function money(n) {
  return (Math.round(Number(n) * 100) / 100).toFixed(2);
}

function nowIso() {
  return new Date().toISOString();
}

function rid(prefix) {
  return `${prefix}${randomBytes(6).toString('hex').toUpperCase()}`;
}

class CjError extends Error {
  constructor(code, message, { http: httpStatus = 200, data = null } = {}) {
    super(message);
    this.code = code;
    this.httpStatus = httpStatus;
    this.data = data;
  }
}

export function createMockServer(options = {}) {
  const cfg = {
    apiKey: options.apiKey ?? process.env.CJ_MOCK_API_KEY ?? 'mock_cj_api_key',
    openId: options.openId ?? process.env.CJ_MOCK_OPEN_ID ?? 'mock_cj_open_id',
    webhookUrl: options.webhookUrl ?? process.env.CJ_MOCK_WEBHOOK_URL ?? '',
    balance: Number(options.balance ?? process.env.CJ_MOCK_BALANCE ?? 1000),
    log: options.log ?? ((line) => console.log(line)),
  };

  const state = {
    token: null, // {accessToken, issuedAt, expiry}
    stock: new Map(), // vid → 数量
    orders: new Map(), // orderId → order
    byNumber: new Map(), // orderNumber → 当前 orderId
    aliases: new Map(), // 旧 orderId → 新 orderId（change-id）
    trackHistory: new Map(), // 旧运单号 → {orderId, current}
    callbacks: {}, // webhook/set：主题键 → 回调地址
    faults: [], // {kind, path, remaining, delayMs}
    freightSurcharge: 0, // 下单时运费比试算多收的金额（/_mock/freight，模拟试算后运费上涨）
    requests: [], // 摘要
    webhooks: [], // 推送记录（含报文与签名，测试可原样重放）
    disputes: new Map(),
    wallet: { balance: cfg.balance, txns: [] },
    seq: 0,
  };
  for (const p of CATALOG) for (const v of p.variants) state.stock.set(v.vid, 100);

  function variant(vid) {
    for (const p of CATALOG) for (const v of p.variants) if (v.vid === vid) return { product: p, variant: v };
    return null;
  }

  function nextId(prefix) {
    state.seq += 1;
    return `${prefix}${Date.now().toString(36).toUpperCase()}${String(state.seq).padStart(4, '0')}`;
  }

  function orderOf(id) {
    let cur = id;
    for (let i = 0; i < 5 && state.aliases.has(cur); i++) cur = state.aliases.get(cur);
    return state.orders.get(cur) ?? null;
  }

  function publicOrder(o) {
    const out = {
      orderId: o.orderId,
      orderNum: o.orderNumber,
      cjOrderId: o.orderId,
      shipmentOrderId: o.shipmentOrderId ?? null,
      orderStatus: o.status,
      subStatus: o.subStatus ?? null,
      logisticName: o.logisticName,
      productAmount: money(o.goods),
      postageAmount: money(o.postage),
      orderAmount: money(o.goods + o.postage + o.packaging),
      trackNumber: o.trackNumber ?? null,
      trackingProvider: o.trackNumber ? 'USPS' : null,
      paymentDate: o.paidAt ?? null,
      createDate: o.createdAt,
      updateDate: o.updatedAt,
      isSandbox: o.sandbox ? 1 : 0,
      productList: o.lines.map((l) => ({
        vid: l.vid,
        quantity: l.quantity,
        sellPrice: money(l.price),
        lineItemId: l.lineItemId,
        storeLineItemId: l.storeLineItemId ?? null,
        isPackaging: !!l.isPackaging,
      })),
    };
    return out;
  }

  function touch(o) {
    o.updatedAt = nowIso();
  }

  // ---------- webhook ----------

  const TOPIC_KEY = { ORDER: 'order', ORDERSPLIT: 'order', LOGISTIC: 'logistics', STOCK: 'stock', PRODUCT: 'product', VARIANT: 'product', DISPUTE_INFO: 'dispute', WALLET: 'wallet' };

  async function push(type, params, messageType = 'UPDATE') {
    const messageId = rid('MSG');
    const body = Buffer.from(JSON.stringify({ messageId, type, messageType, params }), 'utf8');
    const sign = signWebhook(cfg.openId, body);
    const url = state.callbacks[TOPIC_KEY[type]] || cfg.webhookUrl;
    const record = { messageId, type, url: url || null, at: nowIso(), body: body.toString('utf8'), sign };
    if (url) {
      try {
        const res = await fetch(url, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', sign },
          body,
          signal: AbortSignal.timeout(3000), // CJ 要求 3 秒内 200，不重推
        });
        record.status = res.status;
      } catch (e) {
        record.error = e?.name || 'error';
      }
    } else {
      record.error = 'no callback url';
    }
    state.webhooks.push(record);
    if (state.webhooks.length > 500) state.webhooks.shift();
    cfg.log(`webhook ${type} ${messageId} -> ${record.status ?? record.error}`);
    return { messageId, type, status: record.status ?? null, error: record.error ?? null };
  }

  function orderParams(o, extra = {}) {
    return {
      cjOrderId: o.orderId,
      orderNumber: o.orderNumber,
      orderStatus: o.status,
      subStatus: o.subStatus ?? null,
      logisticName: o.logisticName,
      trackNumber: o.trackNumber ?? null,
      trackingProvider: o.trackNumber ? 'USPS' : null,
      createDate: o.createdAt,
      updateDate: o.updatedAt,
      payDate: o.paidAt ?? null,
      ...extra,
    };
  }

  // ---------- 故障 ----------

  function takeFault(path) {
    const i = state.faults.findIndex((f) => !f.path || path.includes(f.path));
    if (i < 0) return null;
    const f = state.faults[i];
    f.remaining -= 1;
    if (f.remaining <= 0) state.faults.splice(i, 1);
    return f;
  }

  // ---------- CJ 接口 ----------

  function requireToken(req) {
    const t = req.headers['cj-access-token'];
    if (!state.token || t !== state.token.accessToken) throw new CjError(1600001, 'Invalid API key or access token');
  }

  function issueToken(body) {
    if (!body?.apiKey || body.apiKey !== cfg.apiKey) throw new CjError(1600001, 'Invalid API key or access token');
    const now = Date.now();
    if (!state.token || now - state.token.issuedAt > DAY_MS) {
      // 24 小时内重复换取返回同一个 token（CJ 文档），有效期 180 天
      state.token = { accessToken: rid('CJTOKEN'), refreshToken: rid('CJREFRESH'), issuedAt: now, expiry: now + 180 * DAY_MS };
    }
    return {
      openId: cfg.openId,
      accessToken: state.token.accessToken,
      accessTokenExpiryDate: new Date(state.token.expiry).toISOString(),
      refreshToken: state.token.refreshToken,
      refreshTokenExpiryDate: new Date(state.token.expiry).toISOString(),
      createDate: new Date(state.token.issuedAt).toISOString(),
    };
  }

  function freight(body) {
    let grams = 0;
    for (const p of body?.products ?? []) {
      const v = variant(p.vid);
      grams += (v?.variant.variantWeight ?? 300) * Number(p.quantity || 1);
    }
    return LOGISTICS.map((l) => ({
      logisticName: l.logisticName,
      logisticAging: l.logisticAging,
      logisticPrice: Number(money(l.base + (l.perKg * grams) / 1000)),
      totalPostageFee: Number(money(l.base + (l.perKg * grams) / 1000)),
      taxesFee: 0,
      clearanceOperationFee: 0,
    }));
  }

  function createOrder(body) {
    const number = body?.orderNumber;
    if (!number) throw new CjError(16900403, 'orderNumber can not be empty');
    for (const f of ['shippingCountryCode', 'shippingCustomerName', 'shippingAddress', 'logisticName', 'fromCountryCode']) {
      if (!body[f]) throw new CjError(16900403, `${f} can not be empty`);
    }
    if (!Array.isArray(body.products) || body.products.length === 0) throw new CjError(16900403, 'products can not be empty');
    const existing = state.byNumber.get(number);
    if (existing) {
      const o = orderOf(existing);
      throw new CjError(1603003, 'Order exist, please do not duplicate create (ORDER_CODE_EXIST)', {
        data: { orderId: o.orderId, orderNumber: number, orderStatus: o.status },
      });
    }
    const orderId = nextId('CJ');
    const lines = body.products.map((p, i) => {
      const v = variant(p.vid);
      if (!v) throw new CjError(1603000, `variant ${p.vid} not found`);
      return {
        vid: p.vid,
        quantity: Number(p.quantity || 1),
        price: Number(v.variant.variantSellPrice),
        lineItemId: `${orderId}-L${i + 1}`,
        storeLineItemId: p.storeLineItemId ?? null,
      };
    });
    const goods = lines.reduce((s, l) => s + l.price * l.quantity, 0);
    const route = freight(body).find((x) => x.logisticName === body.logisticName);
    if (!route) throw new CjError(1605001, 'logistic invalid');
    const o = {
      orderId,
      orderNumber: number,
      status: 'CREATED',
      subStatus: null,
      logisticName: body.logisticName,
      lines,
      goods,
      postage: Number(money(route.totalPostageFee + state.freightSurcharge)),
      packaging: 0,
      sandbox: !!body.isSandbox,
      createdAt: nowIso(),
      updatedAt: nowIso(),
    };
    state.orders.set(orderId, o);
    state.byNumber.set(number, orderId);
    return { orderId, orderNumber: number, orderStatus: 'CREATED', interceptOrderReasons: [] };
  }

  function idsOf(body) {
    return (body?.cjOrderIdList ?? []).map((id) => orderOf(id)).filter(Boolean);
  }

  function addCart(body) {
    const orders = idsOf(body);
    if (orders.length === 0) throw new CjError(1603100, 'order not found');
    const intercept = [];
    const ok = [];
    for (const o of orders) {
      const short = o.lines.filter((l) => (state.stock.get(l.vid) ?? 0) < l.quantity);
      if (short.length > 0 && (o.status === 'CREATED' || o.status === 'IN_CART')) {
        intercept.push({
          orderCode: o.orderId,
          interceptReason: [{ interceptReasonCode: 'OUT_OF_STOCK', simpleTip: 'Out of stock', completeTip: 'Inventory shortage' }],
          products: short.map((l) => ({ productCode: l.vid, quantity: l.quantity, productTip: 'Out of stock' })),
        });
        continue;
      }
      if (o.status === 'CREATED') {
        o.status = 'IN_CART';
        touch(o);
      }
      ok.push(o.orderId);
    }
    return { successCount: ok.length, addSuccessOrders: ok, interceptOrders: intercept };
  }

  function confirm(body) {
    const orders = idsOf(body);
    if (orders.length === 0) throw new CjError(1603100, 'order not found');
    const o = orders[0];
    if (o.status !== 'IN_CART' && o.status !== 'UNPAID') {
      return { successCount: 0, submitSuccess: false, result: o.status === 'CREATED' ? 2 : 3, interceptOrders: [] };
    }
    if (!o.shipmentOrderId) o.shipmentOrderId = nextId('SH');
    if (o.status === 'IN_CART') {
      o.status = 'UNPAID';
      touch(o);
    }
    return { successCount: 1, submitSuccess: true, shipmentsId: o.shipmentOrderId, result: 0, interceptOrders: [] };
  }

  function byShipments(id) {
    for (const o of state.orders.values()) if (o.shipmentOrderId === id) return o;
    return null;
  }

  function parentOrder(body) {
    const o = byShipments(body?.shipmentOrderId);
    if (!o) throw new CjError(1603100, 'order not found');
    if (!o.payId) o.payId = nextId('PAY');
    const total = money(o.goods + o.postage + o.packaging);
    return {
      payId: o.payId,
      result: true,
      submitSuccess: true,
      orderMoney: total,
      payExpireTime: new Date(Date.now() + 3 * DAY_MS).toISOString(),
      paymentInformation: { payableAmount: total, actualPayment: total, freight: money(o.postage), couponAmount: '0.00' },
    };
  }

  function pay(body) {
    const o = byShipments(body?.shipmentOrderId);
    if (!o) throw new CjError(1603100, 'order not found');
    if (o.status !== 'UNPAID') return { result: true };
    const total = Number(money(o.goods + o.postage + o.packaging));
    if (state.wallet.balance < total) throw new CjError(1604000, 'Balance is insufficient');
    state.wallet.balance = Number(money(state.wallet.balance - total));
    state.wallet.txns.push({ id: rid('TXN'), type: 'PAY', amount: money(-total), orderId: o.orderId, at: nowIso() });
    for (const l of o.lines) state.stock.set(l.vid, Math.max(0, (state.stock.get(l.vid) ?? 0) - l.quantity));
    o.status = 'UNSHIPPED';
    o.subStatus = 'PENDING';
    o.paidAt = nowIso();
    touch(o);
    return { result: true };
  }

  function deleteOrder(id) {
    const o = orderOf(id);
    if (!o) throw new CjError(1603100, 'order not found');
    if (o.status !== 'CREATED' && o.status !== 'IN_CART') throw new CjError(1603002, 'Order delete fail');
    o.status = 'CANCELLED';
    touch(o);
    return o.orderId;
  }

  function listOrders(q) {
    const number = q.get('orderNumber');
    const list = [];
    if (number) {
      const o = state.byNumber.has(number) ? orderOf(state.byNumber.get(number)) : null;
      if (o) list.push(publicOrder(o));
    } else {
      for (const o of state.orders.values()) list.push(publicOrder(o));
    }
    return { pageNum: 1, pageSize: list.length, total: list.length, list };
  }

  function searchProducts(q) {
    const kw = (q.get('keyWord') || '').toLowerCase();
    const cat = q.get('categoryId');
    const page = Number(q.get('page') || 1);
    const size = Math.min(100, Number(q.get('size') || 20));
    const hits = CATALOG.filter((p) => (!kw || p.productNameEn.toLowerCase().includes(kw)) && (!cat || p.categoryId === cat));
    const slice = hits.slice((page - 1) * size, page * size);
    return {
      pageNumber: page,
      pageSize: size,
      totalRecords: hits.length,
      totalPages: Math.ceil(hits.length / size),
      content: [
        {
          productList: slice.map((p) => ({
            id: p.pid,
            nameEn: p.productNameEn,
            sku: p.productSku,
            bigImage: p.productImageSet[0],
            sellPrice: p.variants[0].variantSellPrice,
            categoryId: p.categoryId,
          })),
        },
      ],
    };
  }

  function productDetail(pid) {
    const p = CATALOG.find((x) => x.pid === pid);
    if (!p) return null;
    return { ...p, productImageSet: JSON.stringify(p.productImageSet), variants: p.variants.map((v) => ({ ...v, pid })) };
  }

  function categories() {
    const firsts = new Map();
    for (const p of CATALOG) {
      const [, , group] = p.categoryId.split('-');
      if (!firsts.has(group)) firsts.set(group, new Map());
      firsts.get(group).set(p.categoryId, p.categoryId);
    }
    return [...firsts.entries()].map(([group, cats]) => ({
      categoryFirstId: `CJC-${group}`,
      categoryFirstName: group,
      categoryFirstList: [
        {
          categorySecondId: `CJC-${group}-ALL`,
          categorySecondName: `${group} all`,
          categorySecondList: [...cats.keys()].map((id) => ({ categoryId: id, categoryName: id })),
        },
      ],
    }));
  }

  function stockOf(vid) {
    if (!variant(vid)) return [];
    const qty = state.stock.get(vid) ?? 0;
    return [
      { vid, areaId: 2, areaEn: 'US Warehouse', countryCode: 'US', cjInventoryNum: qty, factoryInventoryNum: 0, totalInventoryNum: qty },
    ];
  }

  function trackInfo(numbers) {
    const out = [];
    for (const n of numbers) {
      for (const o of state.orders.values()) {
        if (o.trackNumber === n) {
          out.push({
            trackingNumber: n,
            logisticName: o.logisticName,
            trackingFrom: 'US',
            trackingTo: 'US',
            deliveryDay: o.status === 'DELIVERED' ? '3' : null,
            deliveryTime: o.status === 'DELIVERED' ? o.updatedAt : null,
            trackingStatus: o.status === 'DELIVERED' ? 'Delivered' : 'In transit',
            lastMileCarrier: 'USPS',
            lastTrackNumber: n,
          });
        }
      }
    }
    return out;
  }

  function trackHistory(body) {
    return (body?.trackNumbers ?? []).map((n) => {
      const h = state.trackHistory.get(n);
      if (h) {
        const o = orderOf(h.orderId);
        return { trackNumber: n, orderId: o?.orderId ?? h.orderId, cjOrderCode: o?.orderId, currentTrackNumber: o?.trackNumber ?? h.current };
      }
      for (const o of state.orders.values()) {
        if (o.trackNumber === n) return { trackNumber: n, orderId: o.orderId, cjOrderCode: o.orderId, currentTrackNumber: n };
      }
      return { trackNumber: n, currentTrackNumber: null };
    });
  }

  // ---------- 纠纷（S9 用，最小实现） ----------

  function disputeConfirm(body) {
    const o = orderOf(body?.orderId);
    if (!o) throw new CjError(1603100, 'order not found');
    return {
      expectResultOptionList: ['1', '2'],
      disputeReasonList: [
        { disputeReasonId: '1', reasonName: 'Damaged' },
        { disputeReasonId: '2', reasonName: 'Not received' },
        { disputeReasonId: '3', reasonName: 'Wrong item' },
      ],
      maxProductPrice: money(o.goods),
    };
  }

  function disputeCreate(body) {
    const o = orderOf(body?.orderId);
    if (!o) throw new CjError(1603100, 'order not found');
    for (const d of state.disputes.values()) {
      if (d.businessDisputeId === body.businessDisputeId) throw new CjError(1607006, 'dispute exists');
    }
    const id = nextId('DSP');
    const d = {
      disputeId: id,
      businessDisputeId: body.businessDisputeId,
      orderId: o.orderId,
      expectType: String(body.expectType ?? 1),
      status: 'PROCESSING',
      refundAmount: null,
      createDate: nowIso(),
      updateDate: nowIso(),
      messages: [],
    };
    state.disputes.set(id, d);
    return id;
  }

  function publicDispute(d) {
    const { messages, ...rest } = d;
    return { ...rest, messageCount: messages.length };
  }

  // ---------- 路由 ----------

  async function readBody(req) {
    const chunks = [];
    for await (const c of req) chunks.push(c);
    return Buffer.concat(chunks);
  }

  function ok(data) {
    return [200, { code: 200, result: true, message: 'Success', data, requestId: rid('REQ') }];
  }

  async function api(req, url, op, body) {
    const q = url.searchParams;
    if (op === 'authentication/getAccessToken') return ok(issueToken(body));
    requireToken(req);
    switch (`${req.method} ${op}`) {
      case 'GET setting/get':
        return ok({ openId: cfg.openId, setting: { qpsLimit: 1, remainingPoints: 50000 }, isSandbox: true });
      case 'GET product/getCategory':
        return ok(categories());
      case 'GET product/listV2':
        return ok(searchProducts(q));
      case 'GET product/query':
        return ok(productDetail(q.get('pid')));
      case 'GET product/variant/query': {
        const p = productDetail(q.get('pid'));
        return ok(p ? p.variants : []);
      }
      case 'GET product/stock/queryByVid':
        return ok(stockOf(q.get('vid')));
      case 'POST logistic/freightCalculate':
        return ok(freight(body));
      case 'POST shopping/order/createOrderV3':
        return ok(createOrder(body));
      case 'POST shopping/order/addCart':
        return ok(addCart(body));
      case 'POST shopping/order/addCartConfirm':
        return ok(confirm(body));
      case 'POST shopping/order/saveGenerateParentOrder':
        return ok(parentOrder(body));
      case 'POST shopping/order/storeAbnormal/detail':
        return ok({ abnormalSubType: '121', actions: ['PROCEED', 'DELETE'], nextAction: 'PROCEED', detail: 'store abnormal' });
      case 'POST shopping/order/storeAbnormal/resolve':
        return ok({ result: true });
      case 'GET shopping/order/getOrderDetail': {
        const o = orderOf(q.get('orderId'));
        if (!o) throw new CjError(1603100, 'order not found');
        return ok(publicOrder(o));
      }
      case 'POST shopping/order/getOrderDetailBatch': {
        const ids = body?.orderIds ?? [];
        if (ids.length > 100) throw new CjError(1600300, 'Param error');
        return ok(ids.map((id) => orderOf(id)).filter(Boolean).map(publicOrder));
      }
      case 'GET shopping/order/list':
        return ok(listOrders(q));
      case 'DELETE shopping/order/deleteOrder':
        return ok(deleteOrder(q.get('orderId')));
      case 'POST shopping/pay/payBalanceV2':
        return ok(pay(body));
      case 'GET shopping/pay/getBalance':
        return ok({ amount: money(state.wallet.balance), noWithdrawalAmount: '0.00', freezeAmount: '0.00' });
      case 'GET wallet/billingHistory': {
        // 余额流水（平台 SPI S9）：字段为假设，待 CJ 沙箱实测核对
        const from = Number(q.get('startTime') ?? 0);
        const to = Number(q.get('endTime') ?? Date.now() + DAY_MS);
        const pageNum = Math.max(1, Number(q.get('pageNum') ?? 1));
        const pageSize = Math.min(200, Math.max(1, Number(q.get('pageSize') ?? 50)));
        const rows = state.wallet.txns.filter((t) => {
          const at = Date.parse(t.at);
          return at >= from && at < to;
        });
        const list = rows.slice((pageNum - 1) * pageSize, pageNum * pageSize).map((t) => ({
          id: t.id,
          type: t.type,
          amount: t.amount,
          balance: t.balance ?? null,
          createTime: t.at,
          orderId: t.orderId ?? '',
          disputeId: t.disputeId ?? '',
        }));
        return ok({ list, total: rows.length, pageNum, pageSize });
      }
      case 'GET logistic/trackInfo':
        return ok(trackInfo(q.getAll('trackNumber')));
      case 'POST logistic/getOrderTrackHistory':
        return ok(trackHistory(body));
      case 'POST webhook/set': {
        for (const [k, v] of Object.entries(body ?? {})) {
          if (v?.type === 'ENABLE' && Array.isArray(v.callbackUrls) && v.callbackUrls[0]) state.callbacks[k] = v.callbackUrls[0];
          if (v?.type === 'CANCEL') delete state.callbacks[k];
        }
        return ok(true);
      }
      case 'POST disputes/disputeConfirmInfo':
        return ok(disputeConfirm(body));
      case 'POST disputes/uploadFile':
        return ok(`https://cf.cjdropshipping.example/evidence/${rid('F')}.jpg`);
      case 'POST disputes/create':
        return ok(disputeCreate(body));
      case 'GET disputes/getDisputeDetail': {
        const d = state.disputes.get(q.get('disputeId'));
        if (!d) throw new CjError(1005, 'dispute not found');
        return ok(publicDispute(d));
      }
      case 'GET disputes/getDisputeList': {
        const orderId = q.get('orderId');
        return ok({ list: [...state.disputes.values()].filter((d) => !orderId || d.orderId === orderId).map(publicDispute) });
      }
      case 'POST disputes/cancel': {
        const d = state.disputes.get(body?.disputeId);
        if (!d) throw new CjError(1005, 'dispute not found');
        d.status = 'CANCELLED';
        d.updateDate = nowIso();
        return ok(true);
      }
      case 'POST disputes/reply': {
        const d = state.disputes.get(body?.disputeId);
        if (!d) throw new CjError(1005, 'dispute not found');
        d.messages.push({ at: nowIso(), length: String(body?.messageText ?? '').length });
        return ok(true);
      }
      default:
        throw new CjError(1600101, 'Interface not found', { http: 404 });
    }
  }

  // ---------- 控制端点 ----------

  function findByNumber(number, orderId) {
    if (orderId) return orderOf(orderId);
    const id = state.byNumber.get(number);
    return id ? orderOf(id) : null;
  }

  async function control(req, url, body) {
    const p = url.pathname;
    if (req.method === 'GET' && p === '/_mock/health') return [200, { ok: true }];
    if (req.method === 'GET' && p === '/_mock/requests') return [200, { requests: state.requests }];
    if (req.method === 'GET' && p === '/_mock/webhooks') return [200, { webhooks: state.webhooks, callbacks: state.callbacks }];
    if (p === '/_mock/wallet') {
      if (req.method === 'POST' && body?.balance != null) {
        state.wallet.balance = Number(body.balance);
        state.wallet.txns.push({ id: rid('TXN'), type: 'ADJUST', amount: money(body.balance), at: nowIso() });
      }
      return [200, { balance: money(state.wallet.balance), txns: state.wallet.txns }];
    }
    if (req.method === 'POST' && p === '/_mock/wallet/txns') {
      // 追加或按 id 替换一条流水（S9 对账测试造差异）；不改余额，除非 applyBalance = true
      const t = {
        id: String(body?.id ?? rid('TXN')),
        type: String(body?.type ?? 'ADJUST'),
        amount: money(Number(body?.amount ?? 0)),
        orderId: body?.orderId ?? '',
        disputeId: body?.disputeId ?? '',
        at: body?.at ?? nowIso(),
      };
      const i = state.wallet.txns.findIndex((x) => x.id === t.id);
      if (i >= 0) state.wallet.txns[i] = { ...state.wallet.txns[i], ...t };
      else state.wallet.txns.push(t);
      if (body?.applyBalance) state.wallet.balance = Number(money(state.wallet.balance + Number(t.amount)));
      return [200, { txn: t, balance: money(state.wallet.balance) }];
    }
    {
      const dm = p.match(/^\/_mock\/disputes\/([^/]+)\/resolve$/);
      if (req.method === 'POST' && dm) {
        // 运营在 CJ 侧处理纠纷（S9 索赔跟踪测试）：status = APPROVED / REJECTED / COMPLETED；退款退回余额并记 DISPUTE_REFUND 流水
        let d = state.disputes.get(dm[1]);
        if (!d) d = [...state.disputes.values()].find((x) => x.businessDisputeId === dm[1]);
        if (!d) return [404, { error: 'dispute not found' }];
        d.status = String(body?.status ?? 'COMPLETED');
        if (body?.refundAmount != null) {
          d.refundAmount = money(Number(body.refundAmount));
          state.wallet.balance = Number(money(state.wallet.balance + Number(body.refundAmount)));
          state.wallet.txns.push({ id: rid('TXN'), type: 'DISPUTE_REFUND', amount: d.refundAmount, orderId: d.orderId, disputeId: d.disputeId, at: nowIso() });
        }
        d.updateDate = nowIso();
        return [200, { dispute: publicDispute(d) }];
      }
    }
    if (req.method === 'POST' && p === '/_mock/faults') {
      const f = { kind: String(body?.kind ?? ''), path: body?.path ?? '', remaining: Number(body?.count ?? 1), delayMs: Number(body?.delayMs ?? 30000) };
      if (!['429', '1600200', '1600201', '1600014', '500', 'timeout', 'drop'].includes(f.kind)) return [400, { error: 'unknown fault kind' }];
      state.faults.push(f);
      return [200, { faults: state.faults }];
    }
    if (p === '/_mock/freight') {
      if (req.method === 'POST') state.freightSurcharge = Math.max(0, Number(body?.surcharge ?? 0));
      if (req.method === 'DELETE') state.freightSurcharge = 0;
      return [200, { surcharge: money(state.freightSurcharge) }];
    }
    if (req.method === 'DELETE' && p === '/_mock/faults') {
      state.faults.length = 0;
      return [200, { faults: [] }];
    }
    let m = p.match(/^\/_mock\/stock\/([^/]+)$/);
    if (m && req.method === 'POST') {
      const vid = decodeURIComponent(m[1]);
      if (!variant(vid)) return [404, { error: 'unknown vid' }];
      state.stock.set(vid, Math.max(0, Number(body?.quantity ?? 0)));
      const v = variant(vid);
      const webhook = await push('STOCK', { [vid]: stockOf(vid) });
      return [200, { vid, pid: v.product.pid, quantity: state.stock.get(vid), webhook }];
    }
    // 货源变体下架 / 改价（平台 SPI S10）：推 VARIANT DELETE / VARIANT UPDATE（带 variantSellPrice，核心据此记成本变化）
    m = p.match(/^\/_mock\/variants\/([^/]+)\/(delist|price)$/);
    if (m && req.method === 'POST') {
      const vid = decodeURIComponent(m[1]);
      const v = variant(vid);
      if (!v) return [404, { error: 'unknown vid' }];
      if (m[2] === 'delist') {
        const webhook = await push('VARIANT', { pid: v.product.pid, vid, updateDate: nowIso() }, 'DELETE');
        return [200, { vid, pid: v.product.pid, webhook }];
      }
      const price = Number(body?.price);
      if (!Number.isFinite(price) || price <= 0) return [400, { error: 'price must be > 0' }];
      v.variant.variantSellPrice = price.toFixed(2);
      const webhook = await push('VARIANT', { pid: v.product.pid, vid, variantSellPrice: v.variant.variantSellPrice, currency: 'USD', updateDate: nowIso() });
      return [200, { vid, pid: v.product.pid, price: v.variant.variantSellPrice, webhook }];
    }
    m = p.match(/^\/_mock\/orders\/([^/]+)\/(advance|split|tracking|change-id)$/);
    if (m && req.method === 'POST') {
      const number = decodeURIComponent(m[1]);
      const o = findByNumber(number, url.searchParams.get('orderId') || body?.orderId);
      if (!o) return [404, { error: 'unknown order' }];
      const action = m[2];
      if (action === 'advance') {
        const cur = o.subStatus ? `${o.status}:${o.subStatus}` : o.status;
        const target = body?.to ? String(body.to) : ADVANCE[ADVANCE.indexOf(cur) + 1];
        if (!target || !ADVANCE.includes(target)) return [409, { error: `cannot advance from ${cur}` }];
        if (cur === 'UNPAID') {
          // 同沙箱 simulatePay：不扣余额
          o.paidAt = nowIso();
        }
        const [st, sub] = target.split(':');
        o.status = st;
        o.subStatus = sub ?? null;
        if (st === 'SHIPPED' && !o.trackNumber) o.trackNumber = `92${Date.now()}${String(state.seq++).padStart(3, '0')}`;
        touch(o);
        const webhooks = [await push('ORDER', orderParams(o))];
        if (st === 'SHIPPED') {
          webhooks.push(await push('LOGISTIC', { orderId: o.orderId, storeOrderNumbers: [o.orderNumber], logisticName: o.logisticName, trackingNumber: o.trackNumber, trackingProvider: 'USPS', trackingStatus: 1, logisticsTrackEvents: '[]' }));
        }
        return [200, { order: publicOrder(o), webhooks }];
      }
      if (action === 'split') {
        if (o.lines.reduce((s, l) => s + l.quantity, 0) < 2) return [409, { error: 'nothing to split' }];
        // 拆成两个新订单：行数 ≥ 2 时按行分，否则把数量分成两半；原单保留原状态（不报取消，免得对账误判）
        const partsLines = o.lines.length >= 2
          ? [o.lines.slice(0, Math.ceil(o.lines.length / 2)), o.lines.slice(Math.ceil(o.lines.length / 2))]
          : [[{ ...o.lines[0], quantity: Math.ceil(o.lines[0].quantity / 2) }], [{ ...o.lines[0], quantity: Math.floor(o.lines[0].quantity / 2) }]];
        const parts = partsLines.map((lines) => {
          const id = nextId('CJ');
          const goods = lines.reduce((s, l) => s + l.price * l.quantity, 0);
          const part = { ...o, orderId: id, lines: lines.map((l, i) => ({ ...l, lineItemId: `${id}-L${i + 1}` })), goods, postage: o.postage / 2, trackNumber: null, splitFrom: o.orderId, createdAt: nowIso(), updatedAt: nowIso() };
          state.orders.set(id, part);
          return part;
        });
        o.splitInto = parts.map((x) => x.orderId);
        state.byNumber.set(o.orderNumber, parts[0].orderId);
        const webhook = await push('ORDERSPLIT', {
          originalOrderId: o.orderId,
          orderNumber: o.orderNumber,
          orderSplitTime: nowIso(),
          splitOrderList: parts.map((x) => ({ orderId: x.orderId, orderCode: x.orderId, orderStatus: 2, productList: x.lines.map((l) => ({ vid: l.vid, quantity: l.quantity })) })),
        });
        return [200, { original: o.orderId, parts: parts.map(publicOrder), webhook }];
      }
      if (action === 'tracking') {
        if (!o.trackNumber) return [409, { error: 'order not shipped' }];
        const old = o.trackNumber;
        o.trackNumber = body?.trackNumber ? String(body.trackNumber) : `93${Date.now()}${String(state.seq++).padStart(3, '0')}`;
        state.trackHistory.set(old, { orderId: o.orderId, current: o.trackNumber });
        touch(o);
        const webhook = await push('LOGISTIC', { orderId: o.orderId, storeOrderNumbers: [o.orderNumber], logisticName: o.logisticName, trackingNumber: o.trackNumber, oldTrackingNumber: old, trackingProvider: 'USPS', trackingStatus: 1, logisticsTrackEvents: '[]' });
        return [200, { order: publicOrder(o), previous: old, webhook }];
      }
      // change-id：CJ 换了订单 id（如 vid 不是 CJ SKU 时），旧 id 仍能查到（指向新单）
      const old = o.orderId;
      const neu = nextId('CJ');
      state.orders.delete(old);
      o.orderId = neu;
      state.orders.set(neu, o);
      state.aliases.set(old, neu);
      if (state.byNumber.get(o.orderNumber) === old) state.byNumber.set(o.orderNumber, neu);
      touch(o);
      const webhook = await push('ORDER', orderParams(o, { originalOrderId: old }));
      return [200, { previous: old, order: publicOrder(o), webhook }];
    }
    return [404, { error: 'unknown control endpoint' }];
  }

  // ---------- 服务器 ----------

  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://cj-mock');
    const raw = await readBody(req);
    let body = null;
    if (raw.length > 0) {
      try {
        body = JSON.parse(raw.toString('utf8'));
      } catch {
        body = null;
      }
    }
    let status;
    let payload;
    if (url.pathname.startsWith('/_mock/')) {
      try {
        [status, payload] = await control(req, url, body);
      } catch (e) {
        status = 500;
        payload = { error: 'mock control failed' };
        cfg.log(`error ${req.method} ${url.pathname}: ${e?.stack || e}`);
      }
    } else if (url.pathname.startsWith(API)) {
      const op = url.pathname.slice(API.length);
      const record = { method: req.method, op, at: nowIso() };
      if (op === 'shopping/order/createOrderV3' && body?.orderNumber) record.orderNumber = body.orderNumber;
      state.requests.push(record);
      if (state.requests.length > 2000) state.requests.shift();
      const fault = op === 'authentication/getAccessToken' && !state.faults.some((f) => f.path && op.includes(f.path)) ? null : takeFault(op);
      if (fault) {
        record.fault = fault.kind;
        if (fault.kind === 'drop') {
          res.socket.destroy();
          cfg.log(`${req.method} ${url.pathname} dropped`);
          return;
        }
        if (fault.kind === 'timeout') {
          // 先照常处理（建单等已发生），再迟迟不应答，客户端读超时
          try {
            await api(req, url, op, body);
          } catch {
            // 忽略
          }
          setTimeout(() => res.socket.destroy(), fault.delayMs).unref();
          cfg.log(`${req.method} ${url.pathname} hanging ${fault.delayMs}ms`);
          return;
        }
        const code = fault.kind === '429' ? 1600200 : fault.kind === '500' ? 1600000 : Number(fault.kind);
        status = fault.kind === '429' ? 429 : fault.kind === '500' ? 500 : 200;
        payload = { code, result: false, message: `mock fault ${fault.kind}`, data: null, requestId: rid('REQ') };
        record.status = status;
      } else {
        try {
          [status, payload] = await api(req, url, op, body);
        } catch (e) {
          if (e instanceof CjError) {
            status = e.httpStatus;
            payload = { code: e.code, result: false, message: e.message, data: e.data, requestId: rid('REQ') };
          } else {
            status = 500;
            payload = { code: 1600000, result: false, message: 'System busy', data: null };
            cfg.log(`error ${req.method} ${url.pathname}: ${e?.stack || e}`);
          }
        }
        record.status = status;
        record.code = payload?.code;
      }
    } else {
      status = 404;
      payload = { code: 1600101, result: false, message: 'Interface not found', data: null };
    }
    const out = Buffer.from(JSON.stringify(payload), 'utf8');
    const headers = { 'Content-Type': 'application/json', 'Content-Length': out.length };
    if (status === 429) headers['Retry-After'] = '1';
    res.writeHead(status, headers);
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
  const port = Number(process.env.PORT || 12116);
  const { server, config, close } = createMockServer();
  server.listen(port, '0.0.0.0', () => {
    console.log(`cj-mock listening on :${port} webhook=${config.webhookUrl || '(none)'}`);
  });
  for (const sig of ['SIGTERM', 'SIGINT']) {
    process.on(sig, () => {
      close().then(() => process.exit(0));
      setTimeout(() => process.exit(0), 2000).unref();
    });
  }
}
