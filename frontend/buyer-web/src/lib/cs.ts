import { request, newIdempotencyKey, formatMoney, type BuyerComponents } from "@yuanyuan/api-client";
import { DEFAULT_LOCALE } from "@/i18n/config";
import { codeText, type Translator } from "@/i18n/types";
import { formatDateTime } from "@/lib/format";
import { SITE_BUSINESS_ZONE } from "@/lib/site";

type T = Translator<"lib.cs">;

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
export const COMPLAINT_REASONS = ["QUALITY", "NOT_AS_DESCRIBED", "COUNTERFEIT", "SAFETY", "DELIVERY", "SERVICE_ATTITUDE", "OTHER"] as const;

/** 投诉对象（与后端 ComplaintTarget 一致）。 */
/** 投诉对象；文案在 lib.cs.complaintTargets.{码}。 */
export const COMPLAINT_TARGETS = ["OFFER", "DELIVERY", "SELLER"] as const;

/** 举报类型（与后端 ReportNoticeApi 一致）；文案在 lib.cs.reportKinds.{value}。 */
export const REPORT_KINDS = [
  { value: "PROHIBITED_ITEM", ip: false },
  { value: "COUNTERFEIT", ip: false },
  { value: "COPYRIGHT", ip: true },
  { value: "TRADEMARK", ip: true },
  { value: "OTHER", ip: false },
] as const;

/** 投诉裁决 → 买家文案。 */
export function rulingText(ruling: string | undefined, t: T): string | null {
  return ruling === "SUPPORT_COMPLAINANT" || ruling === "REJECT" ? t(`ruling.${ruling}`) : null;
}

/** 咨询类型（与后端 BuyerCaseApi 子类型一致）；文案在 lib.cs.inquiryTypes.{value}。 */
export const INQUIRY_TYPES = ["ORDER_STATUS", "AFTERSALE", "PRE_SALE", "ACCOUNT", "OTHER"] as const;

/** 工单状态 → 买家文案（内部状态合并为 Open / Waiting for you / Resolved / Closed）。 */
export function caseStatusText(status: string | undefined, t: T): string {
  return codeText(t, "caseStatus", status, t("caseStatus.OPEN"));
}

export function compensationText(c: CaseCompensation, t: T, locale: string = DEFAULT_LOCALE): string {
  const amount = c.amount?.amount ? formatMoney({ amount: c.amount.amount, currency: c.amount.currency ?? "USD" }, locale) : "";
  const method = c.payoutMethod === "COUPON" ? t("payoutMethod.COUPON") : t("payoutMethod.OTHER");
  const status =
    c.status === "PAID"
      ? t("compensationStatus.PAID")
      : c.status === "PENDING_PAYOUT" || c.status === "APPROVED"
        ? t("compensationStatus.PROCESSING")
        : c.status === "REJECTED"
          ? t("compensationStatus.REJECTED")
          : t("compensationStatus.OTHER");
  return t("compensation", { amount, method, status });
}

/** 时间按站点业务日时区显示。 */
export function dateText(iso?: string, locale: string = DEFAULT_LOCALE, zone: string = SITE_BUSINESS_ZONE): string {
  return formatDateTime(iso, locale, { timeZone: zone });
}
