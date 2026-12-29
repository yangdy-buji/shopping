// 平台收付通（iteration-5 #1070）：合单支付、补差、分账与回退、按子单退款、二级商户进件。报文与官方同形，只实现接入包用到的部分：
//   POST /v3/combine-transactions/{native|jsapi|h5}；GET …/out-trade-no/{no}；POST …/out-trade-no/{no}/close
//   POST /v3/ecommerce/subsidies/create
//   POST /v3/ecommerce/profitsharing/orders；GET 同路径；GET …/orders/{微信订单号}/amounts；POST …/finish-order、…/returnorders、…/receivers/add
//   POST /v3/ecommerce/refunds/apply；GET /v3/ecommerce/refunds/out-refund-no/{no}?sub_mchid=
//   POST /v3/merchant/media/upload；POST /v3/ecommerce/applyments/；GET …/out-request-no/{no}
// 资金按子单记账：frozen 是二级商户冻结的钱（付款额减手续费，加补差），available 是二级商户可用余额（全部子单共用）。
// 分账为异步：受理后下一次查询才有结果。单笔分账比例上限 30%（SHARE_LIMIT），与官方缺省一致。
// 控制接口：付款沿用 POST /_mock/transactions/{合单号}/pay；POST /_mock/applyments/{申请号}/state?state=NEED_SIGN&reason=；
//   GET /_mock/ecommerce（合单、二级商户余额、进件状态）；POST /_mock/sellers/{二级商户号}/balance?fen=（改可用余额，模拟商家已提现）。

import { createHash } from 'node:crypto';

const FEE_RATE = 0.006;
const SHARE_LIMIT = 0.3;

export const freshEcommerce = () => ({ combines: new Map(), refunds: new Map(), sharings: new Map(), returns: new Map(), subsidies: new Map(), applyments: new Map(), balances: new Map(), receivers: [], media: 0 });

/** @param h server.mjs 给的工具：ApiError、fault、nextId、now、notify、rfc3339、beijing、yuan、refundDelay、later、mchid */
export function ecommerceRoutes(h) {
  const { ApiError } = h;
  const st = () => h.state().ecommerce;
  const balance = (sub) => st().balances.get(sub) ?? 0;
  const credit = (sub, fen) => st().balances.set(sub, balance(sub) + fen);
  const subs = () => [...st().combines.values()].flatMap((c) => c.subs);
  const byTxn = (id) => {
    const s = subs().find((x) => x.transactionId && x.transactionId === id);
    if (!s) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '订单不存在');
    return s;
  };
  const required = (b, ...keys) => {
    for (const k of keys) if (b[k] === undefined || b[k] === '') throw new ApiError(400, 'PARAM_ERROR', `${k} 必填`);
  };
  const positive = (n, what) => {
    if (!Number.isInteger(n) || n < 1) throw new ApiError(400, 'PARAM_ERROR', `${what} 须为正整数（分）`);
  };

  const publicSub = (s, c) => ({
    mchid: c.mchid,
    sub_mchid: s.subMchid,
    out_trade_no: s.outTradeNo,
    attach: s.attach,
    trade_type: c.tradeType,
    trade_state: s.state,
    ...(s.transactionId ? { transaction_id: s.transactionId, bank_type: 'OTHERS', success_time: h.rfc3339(c.paidAt) } : {}),
    amount: { total_amount: s.total, currency: 'CNY', payer_amount: s.total, payer_currency: 'CNY' },
  });
  const publicCombine = (c) => ({
    combine_appid: c.appid,
    combine_mchid: c.mchid,
    combine_out_trade_no: c.no,
    ...(c.openid ? { combine_payer_info: { openid: c.openid } } : {}),
    sub_orders: c.subs.map((s) => publicSub(s, c)),
  });

  function create(kind, b, host) {
    h.fault('create');
    required(b, 'combine_appid', 'combine_mchid', 'combine_out_trade_no', 'notify_url');
    if (h.mchid && b.combine_mchid !== h.mchid) throw new ApiError(400, 'MCH_NOT_EXISTS', '商户号不存在');
    const list = b.sub_orders ?? [];
    if (list.length < 1 || list.length > 50) throw new ApiError(400, 'PARAM_ERROR', 'sub_orders 须为 1-50 条');
    if (kind === 'jsapi' && !b.combine_payer_info?.openid) throw new ApiError(400, 'PARAM_ERROR', 'combine_payer_info.openid 必填');
    if (kind === 'h5' && !b.scene_info?.payer_client_ip) throw new ApiError(400, 'PARAM_ERROR', 'scene_info.payer_client_ip 必填');
    for (const s of list) {
      required(s, 'mchid', 'sub_mchid', 'out_trade_no', 'attach', 'description');
      positive(s.amount?.total_amount, 'amount.total_amount');
      if (!/^[A-Za-z0-9_\-|*]{2,32}$/.test(s.out_trade_no)) throw new ApiError(400, 'PARAM_ERROR', 'out_trade_no 格式不对');
    }
    const old = st().combines.get(b.combine_out_trade_no);
    if (old) {
      if (old.state !== 'NOTPAY') throw new ApiError(400, old.state === 'CLOSED' ? 'ORDER_CLOSED' : 'ORDERPAID', `订单状态为 ${old.state}`);
      return old.response;
    }
    const c = {
      no: b.combine_out_trade_no,
      appid: b.combine_appid,
      mchid: b.combine_mchid,
      notifyUrl: b.notify_url,
      tradeType: kind === 'h5' ? 'MWEB' : kind.toUpperCase(),
      openid: b.combine_payer_info?.openid ?? null,
      state: 'NOTPAY',
      subs: list.map((s) => ({
        subMchid: s.sub_mchid,
        outTradeNo: s.out_trade_no,
        attach: s.attach,
        description: s.description,
        total: s.amount.total_amount,
        sharing: s.settle_info?.profit_sharing === true,
        maxSubsidy: s.settle_info?.subsidy_amount ?? 0,
        state: 'NOTPAY',
        frozen: 0,
        shared: 0,
        refunded: 0,
        finished: false,
      })),
    };
    if (kind === 'native') c.response = { code_url: `weixin://wxpay/bizpayurl?pr=${c.no}` };
    else if (kind === 'h5') c.response = { h5_url: `http://${host}/_mock/h5?no=${encodeURIComponent(c.no)}` };
    else c.response = { prepay_id: `wx${h.nextId('')}` };
    st().combines.set(c.no, c);
    return c.response;
  }

  function combineOf(no) {
    const c = st().combines.get(no);
    if (!c) throw new ApiError(404, 'ORDER_NOT_EXIST', '订单不存在');
    return c;
  }

  async function pay(no, openid, sendNotify) {
    const c = combineOf(no);
    if (c.state !== 'NOTPAY') throw new ApiError(400, 'ORDERPAID', `订单状态为 ${c.state}`);
    c.state = 'SUCCESS';
    c.paidAt = h.now();
    c.openid = openid || c.openid || `oMock${createHash('sha1').update(no).digest('hex').slice(0, 20)}`;
    for (const s of c.subs) {
      s.state = 'SUCCESS';
      s.transactionId = h.nextId('4200');
      s.fee = Math.round(s.total * FEE_RATE);
      if (s.sharing) s.frozen = s.total - s.fee;
      else credit(s.subMchid, s.total - s.fee);
    }
    const notification = sendNotify
      ? await h.notify(c.notifyUrl, 'TRANSACTION.SUCCESS', 'transaction', '支付成功', publicCombine(c))
      : { delivered: false, reason: 'notify=false' };
    return { order: publicCombine(c), notification };
  }

  function close(no) {
    h.fault('close');
    const c = combineOf(no);
    if (c.state === 'SUCCESS') throw new ApiError(400, 'ORDERPAID', '订单已支付，不能关单');
    c.state = 'CLOSED';
    for (const s of c.subs) s.state = 'CLOSED';
  }

  function subsidy(b) {
    h.fault('subsidy');
    required(b, 'sub_mchid', 'transaction_id', 'amount', 'description');
    const s = byTxn(b.transaction_id);
    const old = st().subsidies.get(s.outTradeNo);
    if (!old) {
      positive(b.amount, 'amount');
      if (b.amount > s.maxSubsidy) throw new ApiError(400, 'INVALID_REQUEST', '补差金额超过下单时的补差金额');
      if (s.shared > 0 || s.finished) throw new ApiError(400, 'INVALID_REQUEST', '订单已分账，不能补差');
      s.frozen += b.amount;
      st().subsidies.set(s.outTradeNo, { subsidy_id: h.nextId('3008'), amount: b.amount, no: b.out_subsidy_no });
    } else if (old.no !== b.out_subsidy_no || old.amount !== b.amount) {
      throw new ApiError(400, 'INVALID_REQUEST', '一笔订单只能补差一次');
    }
    const r = st().subsidies.get(s.outTradeNo);
    return { sub_mchid: b.sub_mchid, transaction_id: b.transaction_id, subsidy_id: r.subsidy_id, amount: r.amount, description: b.description, result: 'SUCCESS', success_time: h.rfc3339(h.now()) };
  }

  const publicSharing = (x) => ({
    sub_mchid: x.subMchid,
    transaction_id: x.transactionId,
    out_order_no: x.no,
    order_id: x.id,
    status: x.done ? 'FINISHED' : 'PROCESSING',
    receivers: x.receivers.map((r) => ({ ...r, result: x.done ? 'SUCCESS' : 'PENDING' })),
  });

  function share(b) {
    h.fault('sharing');
    required(b, 'sub_mchid', 'transaction_id', 'out_order_no', 'receivers', 'finish');
    const old = st().sharings.get(b.out_order_no);
    if (old) return publicSharing(old);
    const s = byTxn(b.transaction_id);
    if (!s.sharing) throw new ApiError(400, 'INVALID_REQUEST', '订单未标记分账');
    if (s.finished) throw new ApiError(403, 'NOT_ENOUGH', '分账已完结');
    if (s.maxSubsidy > 0 && !st().subsidies.has(s.outTradeNo)) throw new ApiError(400, 'INVALID_REQUEST', '分账补贴还未到账');
    const sum = b.receivers.reduce((n, r) => n + r.amount, 0);
    positive(sum, 'receivers.amount');
    if (sum > s.frozen) throw new ApiError(403, 'NOT_ENOUGH', '分账金额不足');
    if (s.shared + sum > Math.floor(s.total * SHARE_LIMIT)) throw new ApiError(403, 'RULE_LIMIT', '分账金额超出最大分账比例');
    s.frozen -= sum;
    s.shared += sum;
    const x = { no: b.out_order_no, id: h.nextId('3009'), subMchid: b.sub_mchid, transactionId: b.transaction_id, done: false, returned: 0, amount: sum, receivers: b.receivers };
    st().sharings.set(x.no, x);
    if (b.finish) release(s);
    return publicSharing(x);
  }

  function release(s) {
    credit(s.subMchid, s.frozen);
    s.frozen = 0;
    s.finished = true;
  }

  function finish(b) {
    h.fault('sharing');
    required(b, 'sub_mchid', 'transaction_id', 'out_order_no', 'description');
    let x = st().sharings.get(b.out_order_no);
    if (!x) {
      const s = byTxn(b.transaction_id);
      if (s.finished || s.frozen === 0) throw new ApiError(403, 'NOT_ENOUGH', '分账金额为0');
      release(s);
      x = { no: b.out_order_no, id: h.nextId('3009'), subMchid: b.sub_mchid, transactionId: b.transaction_id, done: false, receivers: [] };
      st().sharings.set(x.no, x);
    }
    return { sub_mchid: x.subMchid, transaction_id: x.transactionId, out_order_no: x.no, order_id: x.id };
  }

  function giveBack(b) {
    h.fault('sharing');
    required(b, 'sub_mchid', 'out_order_no', 'out_return_no', 'return_mchid', 'amount', 'description');
    let r = st().returns.get(b.out_return_no);
    if (!r) {
      const x = st().sharings.get(b.out_order_no);
      if (!x) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '分账单不存在');
      positive(b.amount, 'amount');
      if (x.returned + b.amount > x.amount) throw new ApiError(403, 'NOT_ENOUGH', '剩余可回退金额不足');
      x.returned += b.amount;
      credit(b.sub_mchid, b.amount);
      r = { return_no: h.nextId('3010'), amount: b.amount, at: h.now() };
      st().returns.set(b.out_return_no, r);
    }
    return { sub_mchid: b.sub_mchid, out_order_no: b.out_order_no, out_return_no: b.out_return_no, return_no: r.return_no, return_mchid: b.return_mchid, amount: r.amount, result: 'SUCCESS', finish_time: h.rfc3339(r.at) };
  }

  const publicRefund = (r) => ({
    refund_id: r.id,
    out_refund_no: r.no,
    transaction_id: r.sub.transactionId,
    out_trade_no: r.sub.outTradeNo,
    channel: 'ORIGINAL',
    user_received_account: '支付用户零钱',
    create_time: h.rfc3339(r.createdAt),
    ...(r.successAt ? { success_time: h.rfc3339(r.successAt) } : {}),
    status: r.status,
    amount: { refund: r.amount, payer_refund: r.amount, discount_refund: 0, currency: 'CNY' },
  });

  function refund(b) {
    h.fault('refund');
    required(b, 'sub_mchid', 'sp_appid', 'out_refund_no', 'amount');
    const old = st().refunds.get(b.out_refund_no);
    if (old) return publicRefund(old);
    const s = subs().find((x) => x.outTradeNo === b.out_trade_no && x.subMchid === b.sub_mchid);
    if (!s?.transactionId) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '订单不存在或未支付');
    positive(b.amount.refund, 'amount.refund');
    if (b.amount.total !== s.total) throw new ApiError(400, 'PARAM_ERROR', '订单金额与原订单不符');
    if (s.refunded + b.amount.refund > s.total) throw new ApiError(400, 'INVALID_REQUEST', '退款金额超过订单可退金额');
    // 手续费按比例退回：未分账从冻结的钱出，分账后从可用余额出
    const net = b.amount.refund - Math.round(b.amount.refund * FEE_RATE);
    if (s.sharing && !s.finished) {
      if (s.frozen < net) throw new ApiError(403, 'NOT_ENOUGH', '冻结资金不足');
      s.frozen -= net;
    } else {
      if (balance(s.subMchid) < net) throw new ApiError(403, 'NOT_ENOUGH', '二级商户余额不足');
      credit(s.subMchid, -net);
    }
    s.refunded += b.amount.refund;
    s.state = 'REFUND';
    const r = { id: h.nextId('5030'), no: b.out_refund_no, sub: s, amount: b.amount.refund, notifyUrl: b.notify_url, status: 'PROCESSING', createdAt: h.now() };
    st().refunds.set(r.no, r);
    if (h.refundDelay >= 0) h.later(() => settleRefund(r), h.refundDelay);
    const { status, ...accepted } = publicRefund(r); // 官方受理应答没有 status
    return accepted;
  }

  async function settleRefund(r) {
    if (r.status !== 'PROCESSING') return;
    r.status = 'SUCCESS';
    r.successAt = h.now();
    await h.notify(r.notifyUrl, 'REFUND.SUCCESS', 'refund', '退款成功', {
      sp_mchid: h.mchid,
      sub_mchid: r.sub.subMchid,
      out_trade_no: r.sub.outTradeNo,
      transaction_id: r.sub.transactionId,
      out_refund_no: r.no,
      refund_id: r.id,
      refund_status: 'SUCCESS',
      success_time: h.rfc3339(r.successAt),
      user_received_account: '支付用户零钱',
      amount: { total: r.sub.total, refund: r.amount, payer_total: r.sub.total, payer_refund: r.amount },
    });
  }

  function applyment(b) {
    h.fault('applyment');
    required(b, 'out_request_no', 'organization_type', 'merchant_shortname', 'account_info', 'contact_info', 'sales_scene_info');
    if (['2', '4'].includes(b.organization_type)) required(b, 'business_license_info', 'id_card_info');
    if (b.organization_type === '2' && b.account_info.bank_account_type !== '74') throw new ApiError(400, 'PARAM_ERROR', '企业只能用对公账户');
    const old = st().applyments.get(b.out_request_no);
    if (old && old.state !== 'REJECTED') throw new ApiError(400, 'RESOURCE_ALREADY_EXISTS', '存在进行中的申请单');
    // 不留提交的资料，只记状态
    const a = { id: old?.id ?? Number(h.nextId('2')), no: b.out_request_no, state: 'AUDITING', name: b.merchant_shortname };
    st().applyments.set(a.no, a);
    return { applyment_id: a.id, out_request_no: a.no };
  }

  function applymentOf(no) {
    const a = st().applyments.get(no);
    if (!a) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '申请单不存在');
    return a;
  }

  const publicApplyment = (a, host) => ({
    applyment_id: a.id,
    out_request_no: a.no,
    applyment_state: a.state,
    applyment_state_desc: a.state,
    ...(a.state === 'NEED_SIGN' ? { sign_url: `http://${host}/_mock/sign?no=${encodeURIComponent(a.no)}` } : {}),
    ...(a.subMchid ? { sub_mchid: a.subMchid } : {}),
    ...(a.state === 'REJECTED' ? { audit_detail: [{ param_name: a.param || 'id_card_copy', reject_reason: a.reason || '图片不清晰' }] } : {}),
    ...(a.state === 'ACCOUNT_NEED_VERIFY'
      ? { account_validation: { pay_amount: 12, destination_account_number: '7222223333322332', destination_account_name: '财付通支付科技有限公司', destination_account_bank: '招商银行威盛大厦支行', city: '深圳', remark: '入驻账户验证', deadline: h.rfc3339(h.now() + 7 * 86400000) } }
      : {}),
  });

  function applymentState(no, state, reason) {
    const a = applymentOf(no);
    a.state = state;
    a.reason = reason;
    if (['NEED_SIGN', 'FINISH'].includes(state) && !a.subMchid) a.subMchid = `19${String(parseInt(createHash('sha256').update(no).digest('hex').slice(0, 10), 16) % 100000000).padStart(8, '0')}`;
    return a;
  }

  /** 平台账单行：每个子单一行，带特约商户号。 */
  function billRows(date) {
    const rows = [];
    for (const c of st().combines.values()) {
      if (!c.paidAt || !h.beijing(c.paidAt).startsWith(date)) continue;
      for (const s of c.subs) {
        rows.push([h.beijing(c.paidAt), c.appid, c.mchid, s.subMchid, '', s.transactionId, s.outTradeNo, c.openid, c.tradeType, 'SUCCESS', 'OTHERS', 'CNY',
          h.yuan(s.total), '0.00', '0', '0', '0.00', '0.00', '', '', s.description, s.attach, h.yuan(s.fee), '0.60%', h.yuan(s.total), '0.00', '']);
      }
    }
    for (const r of st().refunds.values()) {
      if (r.status !== 'SUCCESS' || !h.beijing(r.successAt).startsWith(date)) continue;
      const fee = -Math.round(r.amount * FEE_RATE);
      rows.push([h.beijing(r.successAt), '', h.mchid, r.sub.subMchid, '', r.sub.transactionId, r.sub.outTradeNo, '', '', 'REFUND', 'OTHERS', 'CNY',
        '0.00', '0.00', r.id, r.no, h.yuan(r.amount), '0.00', 'ORIGINAL', 'SUCCESS', r.sub.description, r.sub.attach, h.yuan(fee), '0.60%', '0.00', h.yuan(r.amount), '']);
    }
    return rows;
  }

  async function control(req, url) {
    let m;
    const path = url.pathname;
    if (req.method === 'GET' && path === '/_mock/ecommerce') {
      return [200, { combines: [...st().combines.values()].map((c) => ({ ...publicCombine(c), funds: c.subs.map(({ outTradeNo, frozen, shared, refunded, finished }) => ({ outTradeNo, frozen, shared, refunded, finished })) })), balances: Object.fromEntries(st().balances), applyments: [...st().applyments.values()], receivers: st().receivers }];
    }
    if (req.method === 'GET' && path === '/_mock/sign') {
      applymentOf(url.searchParams.get('no') ?? '');
      const no = encodeURIComponent(url.searchParams.get('no') ?? '');
      return [200, `<!doctype html><meta charset="utf-8"><title>微信支付模拟服务</title><h1>二级商户签约（模拟）</h1><button onclick="fetch('/_mock/applyments/${no}/state?state=FINISH',{method:'POST'}).then(()=>alert('已签约'))">同意签约</button>`, 'text/html;charset=utf-8'];
    }
    if (req.method !== 'POST') return null;
    if ((m = path.match(/^\/_mock\/applyments\/([^/]+)\/state$/))) return [200, applymentState(decodeURIComponent(m[1]), url.searchParams.get('state') ?? 'FINISH', url.searchParams.get('reason'))];
    if ((m = path.match(/^\/_mock\/sellers\/(\d+)\/balance$/))) {
      st().balances.set(m[1], Number(url.searchParams.get('fen') ?? 0));
      return [200, { sub_mchid: m[1], balance: balance(m[1]) }];
    }
    return null;
  }

  /** 返回 null 表示不是本文件的接口。 */
  function api(req, url, body) {
    const path = url.pathname;
    const post = req.method === 'POST';
    const json = () => JSON.parse(body || '{}');
    let m;
    if (post && (m = path.match(/^\/v3\/combine-transactions\/(native|jsapi|h5)$/))) return [200, create(m[1], json(), req.headers.host)];
    if ((m = path.match(/^\/v3\/combine-transactions\/out-trade-no\/([^/]+)(\/close)?$/))) {
      const no = decodeURIComponent(m[1]);
      if (post && m[2]) {
        close(no);
        return [204, ''];
      }
      h.fault('query');
      return [200, publicCombine(combineOf(no))];
    }
    if (path === '/v3/merchant/media/upload') return [200, { media_id: `MOCK_MEDIA_${(st().media += 1)}` }];
    if (post && path === '/v3/ecommerce/subsidies/create') return [200, subsidy(json())];
    if (path === '/v3/ecommerce/profitsharing/orders') {
      if (post) return [200, share(json())];
      const x = st().sharings.get(url.searchParams.get('out_order_no') ?? '');
      if (!x) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '分账单不存在');
      x.done = true;
      return [200, publicSharing(x)];
    }
    if ((m = path.match(/^\/v3\/ecommerce\/profitsharing\/orders\/([^/]+)\/amounts$/))) return [200, { transaction_id: m[1], unsplit_amount: byTxn(m[1]).frozen }];
    if (post && path === '/v3/ecommerce/profitsharing/finish-order') return [200, finish(json())];
    if (post && path === '/v3/ecommerce/profitsharing/returnorders') return [200, giveBack(json())];
    if (post && path === '/v3/ecommerce/profitsharing/receivers/add') {
      const b = json();
      required(b, 'type', 'account', 'relation_type');
      st().receivers.push(b.account);
      return [200, { type: b.type, account: b.account }];
    }
    if (post && path === '/v3/ecommerce/refunds/apply') return [200, refund(json())];
    if ((m = path.match(/^\/v3\/ecommerce\/refunds\/out-refund-no\/([^/]+)$/))) {
      const r = st().refunds.get(decodeURIComponent(m[1]));
      if (!r || r.sub.subMchid !== url.searchParams.get('sub_mchid')) throw new ApiError(404, 'RESOURCE_NOT_EXISTS', '退款单不存在');
      return [200, publicRefund(r)];
    }
    if (post && path === '/v3/ecommerce/applyments/') return [200, applyment(json())];
    if ((m = path.match(/^\/v3\/ecommerce\/applyments\/out-request-no\/([^/]+)$/))) return [200, publicApplyment(applymentOf(decodeURIComponent(m[1])), req.headers.host)];
    return null;
  }

  /** 付款页与 H5 页用：待付款的合单当作一笔。 */
  const pending = () => [...st().combines.values()].filter((c) => c.state === 'NOTPAY').map((c) => ({ outTradeNo: c.no, total: c.subs.reduce((n, s) => n + s.total, 0), tradeType: c.tradeType }));

  return { api, control, billRows, pending, pay };
}
