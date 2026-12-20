import { moneyText } from "../../site";
import { request, type AdminComponents } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { codeText } from "../../dict";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

type S = AdminComponents["schemas"];
export type PayOrderRow = S["PayOrderRow"];
export type PayOrderDetail = S["PayOrderDetail"];
export type PayRefundRow = S["PayRefundRow"];
export type PayRefundDetail = S["PayRefundDetail"];
export type ReconcileBatch = S["ReconcileBatch"];
export type ReconcileDiff = S["ReconcileDiff"];

export const PAY_STATUS: Record<string, { label: string; color: string }> = {
  WAIT_PAY: { label: t("待支付"), color: "default" },
  PAID: { label: t("已支付"), color: "green" },
  CLOSED: { label: t("已关闭"), color: "default" },
};

export const REFUND_STATUS: Record<string, { label: string; color: string }> = {
  PROCESSING: { label: t("处理中"), color: "blue" },
  SUCCEEDED: { label: t("已退款"), color: "green" },
  FAILED: { label: t("退款失败"), color: "red" },
  OFFLINE_PENDING: { label: t("线下退款待复核"), color: "orange" },
  OFFLINE_DONE: { label: t("线下已退款"), color: "green" },
};

/** 退款业务类型（RefundBizType）；退款单列表与详情走字典显示（UAT §6.2 第 9 条，变更 iteration-5 #756）。 */
export const REFUND_BIZ_TYPE: Record<string, string> = {
  AFTERSALE: t("售后退款"),
  PAID_AFTER_CLOSED: t("关单后到账退款"),
  DUPLICATE_PAYMENT: t("重复支付退款"),
  ADDRESS_CHANGE: t("改地址差额退款"),
};

/** 渠道尝试状态。 */
export const ATTEMPT_STATUS: Record<string, string> = {
  PENDING: t("待发送"),
  PROCESSING: t("处理中"),
  SUCCEEDED: t("成功"),
  FAILED: t("失败"),
  CANCELED: t("已取消"),
};

/** 常见退款失败码（Stripe failure_reason、PayPal、人工标记）；显示为“说明（原码）”，原码留着便于到渠道后台核对。 */
export const REFUND_FAIL_CODE: Record<string, string> = {
  expired_or_canceled_card: t("卡已过期或注销"),
  lost_or_stolen_card: t("卡已挂失"),
  insufficient_funds: t("商户余额不足"),
  declined: t("渠道拒绝"),
  charge_for_pending_refund_disputed: t("该笔交易有拒付争议"),
  merchant_request: t("商户撤回"),
  unknown: t("渠道未说明原因"),
  REFUND_TIME_LIMIT_EXCEEDED: t("超过 PayPal 退款期限"),
  MANUAL_FAILED: t("人工核对后标记失败"),
};

export const failCodeText = (code?: string | null) => codeText(REFUND_FAIL_CODE, code);

/** 支付尝试状态（TxnStatus）；支付单详情走字典显示（变更 iteration-5 #758）。 */
export const TXN_STATUS: Record<string, string> = {
  CREATED: t("已创建"),
  PROCESSING: t("处理中"),
  SUCCEEDED: t("成功"),
  FAILED: t("失败"),
  CANCELED: t("已取消"),
};

/** 支付失败原因（标准化 FailReason，pay_transaction.fail_code）；显示“说明（原码）”。 */
export const PAY_FAIL_REASON: Record<string, string> = {
  CARD_DECLINED: t("卡被拒"),
  INSUFFICIENT_FUNDS: t("余额不足"),
  AUTH_FAILED: t("验证未通过"),
  AUTH_REQUIRED: t("需买家在线验证"),
  EXPIRED_CARD: t("卡已过期"),
  RISK_BLOCKED: t("风控拦截"),
  CHANNEL_ERROR: t("渠道错误"),
  UNKNOWN: t("未知原因"),
};

/** 资金流水类型（pay_flow.type）。 */
export const FLOW_TYPE: Record<string, string> = {
  COLLECT: t("收款"),
  REFUND: t("退款"),
  FEE: t("手续费"),
  DISPUTE: t("拒付扣款"),
  DISPUTE_REVERSAL: t("拒付退回"),
  PAYOUT: t("提现到银行"),
};

/** 退款原因：售后退款为售后原因码，其余为业务类型名。 */
export const refundReasonText = (reason: string | null | undefined, reasonDict: Record<string, string>) =>
  !reason ? "—" : (reasonDict[reason] ?? REFUND_BIZ_TYPE[reason] ?? reason);

export const DIFF_STATUS: Record<string, { label: string; color: string }> = {
  PENDING_NEXT_DAY: { label: t("待次日复核"), color: "default" },
  OPEN: { label: t("待处理"), color: "red" },
  AUTO_FIXED: { label: t("已自动补单"), color: "blue" },
  RESOLVING: { label: t("待复核"), color: "orange" },
  RESOLVED: { label: t("已处理"), color: "green" },
  IGNORED: { label: t("已忽略"), color: "default" },
};

export const DIFF_TYPE: Record<string, string> = {
  CHANNEL_ONLY: t("渠道有、我方无"),
  LOCAL_ONLY: t("我方有、渠道无"),
  AMOUNT_MISMATCH: t("金额不一致"),
  FEE_MISMATCH: t("手续费不一致"),
};

export const OFFLINE_CHANNELS = [
  { value: "CHECK", label: t("支票") },
  { value: "BANK_TRANSFER", label: t("银行转账") },
];

export const money = (m?: { amount?: string; currency?: string } | null) => moneyText(m);
export const time = (v?: string | null) => (v ? formatSiteTime(v) : "—");

const base = "/api/admin/v1/payment";

/** 支付与退款（payment:read；重试与线下退款 payment:refund:manage；对账处置 payment:reconcile）。 */
export const paymentOpsApi = {
  orders: (q: { keyword?: string; status?: string; page: number }) =>
    request<S["PageResultPayOrderRow"]>(`${base}/orders?${qs({ ...q, size: 20 })}`),
  order: (payNo: string) => request<PayOrderDetail>(`${base}/orders/${encodeURIComponent(payNo)}`),
  refunds: (q: { keyword?: string; status?: string; page: number }) =>
    request<S["PageResultPayRefundRow"]>(`${base}/refunds?${qs({ ...q, size: 20 })}`),
  refund: (no: string) => request<PayRefundDetail>(`${base}/refunds/${encodeURIComponent(no)}`),
  counts: () => request<S["PaymentOpsCounts"]>(`${base}/ops-counts`),
  retry: (no: string) =>
    request<PayRefundDetail>(`${base}/refunds/${encodeURIComponent(no)}/retry`, { method: "POST", body: {} }),
  requestOffline: (no: string, body: { channel: string; offlineRef: string; remark?: string }) =>
    request<PayRefundDetail>(`${base}/refunds/${encodeURIComponent(no)}/offline`, { method: "POST", body }),
  reviewOffline: (no: string, approved: boolean) =>
    request<PayRefundDetail>(`${base}/refunds/${encodeURIComponent(no)}/offline/review`, {
      method: "POST",
      body: { approved },
    }),
  batches: (page: number) => request<S["PageResultReconcileBatch"]>(`${base}/reconcile/batches?${qs({ page, size: 20 })}`),
  diffs: (q: { status?: string; day?: string; page: number }) =>
    request<S["PageResultReconcileDiff"]>(`${base}/reconcile/diffs?${qs({ ...q, size: 20 })}`),
  reconcileCounts: () => request<S["ReconcileCounts"]>(`${base}/reconcile/counts`),
  /** 手动对账：provider = stripe / paypal（迭代 5 切片 5E）。 */
  run: (day: string, provider: "stripe" | "paypal" = "stripe") =>
    request<ReconcileBatch>(`${base}/reconcile/runs`, { method: "POST", body: { provider, day } }),
  resolveDiff: (id: string, ignore: boolean, resolution: string) =>
    request<ReconcileDiff>(`${base}/reconcile/diffs/${encodeURIComponent(id)}/resolve`, {
      method: "POST",
      body: { ignore, resolution },
    }),
  reviewDiff: (id: string, approved: boolean) =>
    request<ReconcileDiff>(`${base}/reconcile/diffs/${encodeURIComponent(id)}/review`, {
      method: "POST",
      body: { approved },
    }),
};
