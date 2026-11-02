import { request, type AdminComponents } from "@yuanyuan/api-client";
import { qs } from "../../api";

type S = AdminComponents["schemas"];
export type DisputeRow = S["DisputeRow"];
export type DisputeDetail = S["DisputeDetail"];
export type DisputePage = S["PageResultDisputeRow"];
export type DisputeAssembleResult = S["DisputeAssembleResult"];

/** 生成证据草稿时取不到的来源（由运营按需补充）。 */
export const UNAVAILABLE_LABELS: Record<string, string> = {
  order: "订单",
  shipping: "物流",
  support: "客服工单",
  shipping_address: "收货地址",
  refund_policy_url: "退款政策链接（政策页未开放）",
  customer_purchase_ip: "下单 IP",
  billing_address: "账单地址",
};

const base = "/api/admin/v1/payment/disputes";

/** 拒付状态文案（OPEN / UNDER_REVIEW / WON / LOST / ACCEPTED / INQUIRY_CLOSED）。 */
export const DISPUTE_STATUS: Record<string, { label: string; color?: string }> = {
  OPEN: { label: "待举证", color: "red" },
  UNDER_REVIEW: { label: "发卡行审理中", color: "orange" },
  WON: { label: "胜诉", color: "green" },
  LOST: { label: "败诉", color: "volcano" },
  ACCEPTED: { label: "已接受", color: "default" },
  INQUIRY_CLOSED: { label: "问询关闭", color: "default" },
};

/** 证据字段（渠道文本字段）的中文说明；未列出的显示字段名。 */
export const EVIDENCE_LABELS: Record<string, string> = {
  product_description: "商品描述",
  customer_name: "买家姓名",
  customer_email_address: "买家邮箱",
  customer_purchase_ip: "下单 IP",
  billing_address: "账单地址",
  shipping_address: "收货地址",
  shipping_carrier: "承运商",
  shipping_tracking_number: "运单号",
  shipping_date: "发货日期",
  service_date: "服务日期",
  access_activity_log: "访问记录",
  refund_policy_disclosure: "退款政策告知",
  refund_refusal_explanation: "拒绝退款说明",
  cancellation_policy_disclosure: "取消政策告知",
  cancellation_rebuttal: "取消抗辩",
  duplicate_charge_explanation: "重复扣款说明",
  uncategorized_text: "其他说明",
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
