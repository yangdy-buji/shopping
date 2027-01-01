// 快递鸟即时配送（接口文档 V20260409）模拟：2201 询价、2202 下单、2203 取消试算、2204 取消、2205 查单，推送 103。
// 供接入包 instant-kdniao（连接 kdniao-instant-main）对接，说明见 README.md。状态在内存，日志不打印收发件人。

const OPEN = new Set(['100', '201', '202']);
const STATUS = {
  100: '待接单',
  201: '已接单',
  202: '已到店',
  300: '配送中',
  401: '已完成',
  402: '已退回',
  500: '已取消',
  600: '下单失败',
};
/** 每家运力的起步价（元），只为让报价有高低。 */
const BASE_FEE = { SFTC: 12, SS: 15, DD: 9, UU: 11, FN: 8 };
const MAX_KM = 20;

/** 两点直线距离（米）。 */
export function distance(a, b) {
  const rad = (d) => (Number(d) * Math.PI) / 180;
  const h =
    Math.sin((rad(b.latitude) - rad(a.latitude)) / 2) ** 2 +
    Math.cos(rad(a.latitude)) * Math.cos(rad(b.latitude)) * Math.sin((rad(b.longitude) - rad(a.longitude)) / 2) ** 2;
  return Math.round(2 * 6371000 * Math.asin(Math.sqrt(h)));
}

export function createInstant({ apiKey, customerCode, now, log, sign, time, formEncode }) {
  const fresh = () => ({ orders: new Map(), faults: new Map(), seq: Math.floor(now() / 1000) * 100 });
  let state = fresh();

  const reply = (code, reason, data) => ({
    resultCode: code,
    reason,
    responseTime: time(now()),
    ...(data === undefined ? {} : { data }),
  });
  const ok = (data) => reply(100, '成功', data);

  function invalid(data) {
    for (const side of ['sender', 'receiver']) {
      const p = data[side] ?? {};
      const bad = ['provinceName', 'cityName', 'address', 'name', 'longitude', 'latitude'].find((k) => !p[k]);
      if (bad) return `${side}.${bad} 不能为空`;
      if (!p.mobile && !p.phone) return `${side} 缺少电话`;
    }
    const need = ['goodsType', 'goodsNum', 'totalWeight', 'totalVolume', 'goodsList', 'lbsType'].find((k) => !data[k]);
    return need ? `${need} 不能为空` : null;
  }

  const price = (intraCode, meters) => ((BASE_FEE[intraCode] ?? 10) + Math.max(0, Math.ceil(meters / 1000) - 3) * 2).toFixed(2);

  function quote(data) {
    const bad = invalid(data);
    if (bad) return reply(1001, bad);
    const meters = distance(data.sender, data.receiver);
    if (meters > MAX_KM * 1000) return reply(2012, '超出配送距离');
    return ok(
      String(data.intraCode || 'SFTC').split(',').map((intraCode) => ({
        intraCode,
        resultCode: 100,
        actualTotalFee: price(intraCode, meters),
        totalDistance: meters,
        kdnPreOrderCode: `PRE${intraCode}${(state.seq += 1)}`,
      })),
    );
  }

  function create(data) {
    const bad = (!data.orderCode && 'orderCode 不能为空') || (!data.intraCode && 'intraCode 不能为空') || invalid(data);
    if (bad) return reply(1001, bad);
    if ([...state.orders.values()].some((o) => o.orderCode === data.orderCode)) return reply(2004, '订单编号重复');
    const meters = distance(data.sender, data.receiver);
    if (meters > MAX_KM * 1000) return reply(2012, '超出配送距离');
    const kdnOrderCode = `KDN${(state.seq += 1)}`;
    state.orders.set(kdnOrderCode, {
      kdnOrderCode,
      orderCode: data.orderCode,
      intraCode: data.intraCode,
      orderStatus: '100',
      actualTotalFee: price(data.intraCode, meters),
      notifyUrl: data.notifyUrl ?? '',
      pushes: [],
    });
    return ok({ kdnOrderCode, orderCode: data.orderCode });
  }

  const fee = (o) => (o.orderStatus === '100' ? '0.00' : '2.00');

  function cancel(data, preview) {
    const o = state.orders.get(data.kdnOrderCode);
    if (!o) return reply(2018, '单号不存在');
    if (!OPEN.has(o.orderStatus)) return reply(2999, '当前状态不能取消');
    const totalFee = fee(o);
    if (!preview) {
      o.orderStatus = '500';
      o.cancelCode = data.cancelCode;
      o.punishAmount = totalFee; // 接口取消成功后不再推 500（文档）
    }
    return ok({ kdnOrderCode: o.kdnOrderCode, totalFee });
  }

  const rider = (o) => (['201', '202', '300', '401'].includes(o.orderStatus) ? { courierName: '模拟骑手', courierMobile: '13800000000' } : {});

  function view(o) {
    const out = {
      kdnOrderCode: o.kdnOrderCode,
      orderCode: o.orderCode,
      intraCode: o.intraCode,
      orderStatus: o.orderStatus,
      actualTotalFee: o.actualTotalFee,
    };
    for (const k of ['cancelCode', 'punishAmount', 'failCode', 'failReason']) if (o[k] !== undefined) out[k] = o[k];
    return out;
  }

  function query(data) {
    const o = state.orders.get(data.kdnOrderCode);
    return o ? ok({ ...view(o), ...rider(o) }) : reply(2018, '单号不存在');
  }

  function call(form) {
    if (customerCode && form.customerCode !== customerCode) return reply(1999, '用户 ID 不存在');
    if (apiKey && form.dataSign !== sign(form.requestData ?? '', apiKey)) return reply(1999, '签名错误');
    let data;
    try {
      data = JSON.parse(form.requestData);
    } catch {
      return reply(1002, 'requestData 不是 JSON');
    }
    const fault = state.faults.get(form.interfaceType);
    if (fault && fault.count !== 0) {
      if (fault.count > 0) fault.count -= 1;
      return reply(fault.code, fault.reason || `mock ${fault.code}`);
    }
    switch (form.interfaceType) {
      case '2201':
        return quote(data);
      case '2202':
        return create(data);
      case '2203':
        return cancel(data, true);
      case '2204':
        return cancel(data, false);
      case '2205':
        return query(data);
      default:
        return reply(1002, `不支持的 interfaceType ${form.interfaceType}`);
    }
  }

  async function push(o, orderStatus) {
    if (!o.notifyUrl) return { delivered: false, reason: 'no notifyUrl' };
    const requestData = JSON.stringify({ ...view(o), orderStatus, requestTime: now(), courierInfo: rider(o) });
    const record = { orderStatus, at: new Date(now()).toISOString(), delivered: false };
    try {
      const res = await fetch(o.notifyUrl, {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded;charset=utf-8' },
        body: formEncode({ requestData, customerCode, interfaceType: '103', dataSign: sign(requestData, apiKey) }),
        signal: AbortSignal.timeout(5000),
      });
      record.statusCode = res.status;
      const ack = JSON.parse(await res.text());
      record.delivered = res.ok && Number(ack.resultCode) === 100;
    } catch (e) {
      record.error = String(e?.message ?? e);
    }
    o.pushes.unshift(record);
    log(`instant push ${o.kdnOrderCode} status=${orderStatus} -> ${record.statusCode ?? record.error}`);
    return record;
  }

  async function control(method, url, readBody) {
    if (method === 'GET' && url.pathname === '/_mock/instant/orders') return [200, { orders: [...state.orders.values()] }];
    if (method === 'POST' && url.pathname === '/_mock/instant/fault') {
      let b;
      try {
        b = JSON.parse((await readBody()) || '{}');
      } catch {
        return [400, { error: 'body must be json' }];
      }
      if (!b.type) return [400, { error: 'type is required' }];
      if (b.code) state.faults.set(String(b.type), { code: Number(b.code), reason: b.reason ?? '', count: Number.isInteger(b.count) ? b.count : -1 });
      else state.faults.delete(String(b.type));
      return [200, { faults: Object.fromEntries(state.faults) }];
    }
    const m = url.pathname.match(/^\/_mock\/instant\/orders\/([^/]+)\/advance$/);
    if (method === 'POST' && m) {
      const o = state.orders.get(decodeURIComponent(m[1]));
      if (!o) return [404, { error: 'order not found' }];
      const status = url.searchParams.get('status') ?? '';
      if (status !== '206' && !STATUS[status]) return [400, { error: `status must be 206 or one of ${Object.keys(STATUS).join(',')}` }];
      if (status === '206') o.actualTotalFee = url.searchParams.get('fee') || o.actualTotalFee; // 206 只推最终费用，不改配送状态
      else o.orderStatus = status;
      if (status === '500') o.cancelCode = Number(url.searchParams.get('cancelCode') || 70);
      if (status === '600') o.failCode = Number(url.searchParams.get('failCode') || 2021);
      return [200, { order: view(o), push: await push(o, status) }];
    }
    return [404, { error: 'not found' }];
  }

  return {
    call,
    control,
    reset: () => {
      state = fresh();
    },
  };
}
