import { request, type AdminComponents } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type DisputeRow = S["DisputeRow"];
export type DisputeDetail = S["DisputeDetail"];
export type DisputePage = S["PageResultDisputeRow"];
export type DisputeAssembleResult = S["DisputeAssembleResult"];

/** 生成证据草稿时取不到的来源（由运营按需补充）。 */
export const UNAVAILABLE_LABELS: Record<string, string> = {
  order: t("订单"),
  shipping: t("物流"),
  support: t("客服工单"),
  shipping_address: t("收货地址"),
  refund_policy_url: t("退款政策链接（政策页未开放）"),
  customer_purchase_ip: t("下单 IP"),
  billing_address: t("账单地址"),
};

const base = "/api/admin/v1/payment/disputes";

/** 拒付状态文案（OPEN / UNDER_REVIEW / WON / LOST / ACCEPTED / INQUIRY_CLOSED）。 */
export const DISPUTE_STATUS: Record<string, { label: string; color?: string }> = {
  OPEN: { label: t("待举证"), color: "red" },
  UNDER_REVIEW: { label: t("发卡行审理中"), color: "orange" },
  WON: { label: t("胜诉"), color: "green" },
  LOST: { label: t("败诉"), color: "volcano" },
  ACCEPTED: { label: t("已接受"), color: "default" },
  INQUIRY_CLOSED: { label: t("问询关闭"), color: "default" },
};

/**
 * 拒付原因（渠道原值：Stripe dispute.reason 小写、PayPal reason 大写）；显示“说明（原码）”，原码便于到渠道后台核对（变更 iteration-5 #758）。
 */
export const DISPUTE_REASON: Record<string, string> = {
  bank_cannot_process: t("发卡行无法处理"),
  check_returned: t("支票被退回"),
  credit_not_processed: t("未收到应退款项"),
  customer_initiated: t("买家发起"),
  debit_not_authorized: t("未授权扣款"),
  duplicate: t("重复扣款"),
  fraudulent: t("盗刷 / 欺诈"),
  general: t("一般争议"),
  incorrect_account_details: t("账户信息有误"),
  insufficient_funds: t("余额不足"),
  noncompliant: t("不符合卡组织规则"),
  product_not_received: t("未收到货"),
  product_unacceptable: t("商品不满意 / 与描述不符"),
  subscription_canceled: t("已取消订阅仍扣款"),
  unrecognized: t("买家不认识这笔交易"),
  MERCHANDISE_OR_SERVICE_NOT_RECEIVED: t("未收到货或服务"),
  MERCHANDISE_OR_SERVICE_NOT_AS_DESCRIBED: t("货物或服务与描述不符"),
  UNAUTHORISED: t("未授权交易"),
  CREDIT_NOT_PROCESSED: t("未收到应退款项"),
  DUPLICATE_TRANSACTION: t("重复扣款"),
  INCORRECT_AMOUNT: t("金额有误"),
  PAYMENT_BY_OTHER_MEANS: t("已用其他方式付款"),
  CANCELED_RECURRING_BILLING: t("已取消的定期扣款"),
  PROBLEM_WITH_REMITTANCE: t("汇款问题"),
  OTHER: t("其他"),
};

/** 证据提交结果。 */
export const SUBMISSION_STATUS: Record<string, string> = { SENT: t("已提交"), FAILED: t("提交失败") };

/** 证据字段（渠道文本字段）的中文说明；未列出的显示字段名。 */
export const EVIDENCE_LABELS: Record<string, string> = {
  product_description: t("商品描述"),
  customer_name: t("买家姓名"),
  customer_email_address: t("买家邮箱"),
  customer_purchase_ip: t("下单 IP"),
  billing_address: t("账单地址"),
  shipping_address: t("收货地址"),
  shipping_carrier: t("承运商"),
  shipping_tracking_number: t("运单号"),
  shipping_date: t("发货日期"),
  service_date: t("服务日期"),
  access_activity_log: t("访问记录"),
  refund_policy_disclosure: t("退款政策告知"),
  refund_refusal_explanation: t("拒绝退款说明"),
  cancellation_policy_disclosure: t("取消政策告知"),
  cancellation_rebuttal: t("取消抗辩"),
  duplicate_charge_explanation: t("重复扣款说明"),
  uncategorized_text: t("其他说明"),
};

export interface DisputeFilter {
  status?: string;
  keyword?: string;
}

/** 支付与退款 · 拒付（payment:dispute；接受拒付 payment:dispute:accept，双人复核）。 */
export const disputeApi = {
  list: (f: DisputeFilter, page: number) => request<DisputePage>(`${base}?${qs({ ...f, page, size: 20 })}`),
  detail: (no: string) => request<DisputeDetail>(`${base}/${encodeURIComponent(no)}`),
  fields: () => request<string[]>(`${base}/evidence-fields`),
  update: (no: string, body: { assigneeId?: string; remark?: string }) =>
    request<DisputeRow>(`${base}/${encodeURIComponent(no)}`, { method: "PUT", body }),
  saveEvidence: (no: string, fields: Record<string, string>) =>
    request<DisputeDetail>(`${base}/${encodeURIComponent(no)}/evidence`, { method: "PUT", body: { fields } }),
  /** 生成证据草稿：汇总订单、收货、物流与签收、客服工单与退款政策；默认只补空字段，overwrite 覆盖同名字段。 */
  assembleEvidence: (no: string, overwrite = false) =>
    request<DisputeAssembleResult>(`${base}/${encodeURIComponent(no)}/evidence/assemble`, {
      method: "POST",
      body: { overwrite },
    }),
  submitEvidence: (no: string) =>
    request<DisputeDetail>(`${base}/${encodeURIComponent(no)}/evidence/submit`, { method: "POST" }),
  requestAccept: (no: string, remark?: string) =>
    request<DisputeRow>(`${base}/${encodeURIComponent(no)}/accept`, { method: "POST", body: { remark } }),
  reviewAccept: (no: string, approved: boolean) =>
    request<DisputeRow>(`${base}/${encodeURIComponent(no)}/accept/review`, { method: "POST", body: { approved } }),
};
