import { request, newIdempotencyKey, formatMoney, type BuyerComponents } from "@yuanyuan/api-client";

type S = BuyerComponents["schemas"];
export type CaseItem = S["CaseItem"];
export type CasePage = S["CasePage"];
export type CaseDetail = S["CaseDetail"];
export type CaseMessage = S["CaseMessage"];
export type CaseCompensation = S["CaseCompensation"];
export type CaseComplaint = S["CaseComplaint"];
export type ComplaintUpload = S["ComplaintUpload"];
export type CaseReportResponse = S["CaseReportResponse"];
export type CaseReportRequest = S["CaseReportRequest"];

const BUYER = "/api/buyer/v1/cs";

/** 联系客服与我的服务单（同域 /api/buyer；写接口带 requestId 幂等键，网络重试不重复提交）。 */
export const csApi = {
  create: (body: { subType: string; orderNo?: string; subject: string; content: string }, requestId: string = newIdempotencyKey()) =>
    request<CaseItem>(`${BUYER}/cases`, { method: "POST", body: { ...body, requestId } }),
  list: (page = 1) => request<CasePage>(`${BUYER}/cases?page=${page}&size=20`),
  detail: (caseNo: string) => request<CaseDetail>(`${BUYER}/cases/${encodeURIComponent(caseNo)}`),
  reply: (caseNo: string, content: string, requestId: string = newIdempotencyKey()) =>
    request<void>(`${BUYER}/cases/${encodeURIComponent(caseNo)}/replies`, { method: "POST", body: { content, requestId } }),
  withdraw: (caseNo: string, requestId: string = newIdempotencyKey()) =>
    request<void>(`${BUYER}/cases/${encodeURIComponent(caseNo)}/withdraw`, { method: "POST", body: { requestId } }),
  rate: (caseNo: string, score: number, comment?: string) =>
    request<void>(`${BUYER}/cases/${encodeURIComponent(caseNo)}/rating`, { method: "POST", body: { score, comment } }),
  compensations: () => request<CaseCompensation[]>(`${BUYER}/compensations`),
  switchToManual: (no: string, requestId: string = newIdempotencyKey()) =>
    request<void>(`${BUYER}/compensations/${encodeURIComponent(no)}/switch-to-manual`, { method: "POST", body: { requestId } }),
  /** 发起投诉（迭代 5 切片 5D；同一订单同一原因已有未结投诉时返回已有工单）。 */
  complain: (
    body: { orderNo: string; target: string; offerId?: string; reasonCode: string; description: string; evidenceFileKeys?: string[] },
    requestId: string = newIdempotencyKey(),
  ) => request<CaseItem>(`${BUYER}/complaints`, { method: "POST", body: { ...body, requestId } }),
  /** 投诉证据：先取预签名 PUT，再由浏览器直传对象存储。 */
  evidenceUpload: (contentType: string, contentLength: number) =>
    request<ComplaintUpload>(`${BUYER}/complaints/evidence-uploads`, { method: "POST", body: { contentType, contentLength } }),
  /** 公开举报 / 侵权通知（游客可用；限频，启用人机验证时带 challengeToken）。 */
  report: (body: CaseReportRequest) => request<CaseReportResponse>(`${BUYER}/reports`, { method: "POST", body }),
};

/** 投诉原因（与后端 ComplaintRules.REASONS 一致）。 */
export const COMPLAINT_REASONS: { value: string; label: string }[] = [
  { value: "QUALITY", label: "Quality problem" },
  { value: "NOT_AS_DESCRIBED", label: "Not as described" },
  { value: "COUNTERFEIT", label: "Counterfeit or fake item" },
  { value: "SAFETY", label: "Safety hazard" },
  { value: "DELIVERY", label: "Delivery problem" },
  { value: "SERVICE_ATTITUDE", label: "How I was treated" },
  { value: "OTHER", label: "Something else" },
];

/** 投诉对象（与后端 ComplaintTarget 一致）。 */
export const COMPLAINT_TARGETS: { value: string; label: string }[] = [
  { value: "OFFER", label: "An item in this order" },
  { value: "DELIVERY", label: "The delivery" },
  { value: "SELLER", label: "The seller" },
];

/** 举报类型（与后端 ReportNoticeApi 一致）。 */
export const REPORT_KINDS: { value: string; label: string; ip: boolean }[] = [
  { value: "PROHIBITED_ITEM", label: "Prohibited or unsafe item", ip: false },
  { value: "COUNTERFEIT", label: "Counterfeit item", ip: false },
  { value: "COPYRIGHT", label: "Copyright infringement (DMCA notice)", ip: true },
  { value: "TRADEMARK", label: "Trademark infringement", ip: true },
  { value: "OTHER", label: "Something else", ip: false },
];

/** 投诉裁决 → 买家文案。 */
export function rulingText(ruling?: string): string | null {
  if (ruling === "SUPPORT_COMPLAINANT") return "We upheld your complaint";
  if (ruling === "REJECT") return "We could not support your complaint";
  return null;
}

/** 咨询类型（与后端 BuyerCaseApi 子类型一致）。 */
export const INQUIRY_TYPES: { value: string; label: string }[] = [
  { value: "ORDER_STATUS", label: "Order status or delivery" },
  { value: "AFTERSALE", label: "Return or refund" },
  { value: "PRE_SALE", label: "Question about a product" },
  { value: "ACCOUNT", label: "Account" },
  { value: "OTHER", label: "Something else" },
];

/** 工单状态 → 买家文案（内部状态合并为 Open / Waiting for you / Resolved / Closed）。 */
export function caseStatusText(status?: string): string {
  switch (status) {
    case "WAIT_REQUESTER":
      return "Waiting for your reply";
    case "RESOLVED":
      return "Resolved";
    case "CLOSED":
      return "Closed";
    default:
      return "Open";
  }
}

export function compensationText(c: CaseCompensation): string {
  const amount = c.amount?.amount ? formatMoney({ amount: c.amount.amount, currency: c.amount.currency ?? "USD" }) : "";
  const method = c.payoutMethod === "COUPON" ? "service credit coupon" : "manual payout";
  const status =
    c.status === "PAID" ? "issued" : c.status === "PENDING_PAYOUT" || c.status === "APPROVED" ? "being processed" : c.status === "REJECTED" ? "declined" : "under review";
  return `${amount} ${method} — ${status}`;
}

export function dateText(iso?: string): string {
  return iso ? new Date(iso).toLocaleString("en-US", { timeZone: "America/Los_Angeles" }) : "";
}
