import { newIdempotencyKey, request, type AdminComponents, type Money } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type PriceOfferOverview = S["PriceOfferOverview"];
export type PriceLineItem = S["PriceLineItem"];
export type PriceLogItem = S["PriceLogItem"];
export type PriceApprovalItem = S["PriceApprovalItem"];
export type PriceGuardrailItem = S["PriceGuardrailItem"];
export type PriceGuardrailRequest = S["PriceGuardrailRequest"];
export type PriceChangeResult = S["PriceChangeResultResponse"];
export type PriceItemResult = S["PriceItemResultItem"];
export type PriceStrikeEvidence = S["PriceStrikeEvidenceResponse"];

export type PriceType = "REGULAR" | "SALE" | "COST";

const base = "/api/admin/v1/prices";
const usd = (amount: string): Money => ({ amount, currency: "USD" });

/** 价格管理与价格治理接口（员工以自营商家视角）。改价的 requestId 每次提交新生成，是后端幂等键。 */
export const priceApi = {
  offer: (offerId: string) => request<PriceOfferOverview>(`${base}/offers/${encodeURIComponent(offerId)}`),
  logs: (offerId: string, page: number, size = 20) =>
    request<S["PageResultPriceLogItem"]>(`${base}/offers/${encodeURIComponent(offerId)}/logs?page=${page}&size=${size}`),
  change: (offerId: string, type: PriceType, amount: string, startAt?: string, endAt?: string, reason?: string) =>
    request<PriceChangeResult>(`${base}/changes`, {
      method: "POST",
      body: { requestId: newIdempotencyKey(), reason, items: [{ offerId, type, amount: usd(amount), startAt, endAt }] },
    }),
  confirm: (requestId: string) => request<PriceChangeResult>(`${base}/changes/${encodeURIComponent(requestId)}/confirm`, { method: "POST" }),
  cancelSale: (priceId: string) => request<void>(`${base}/sales/${priceId}/cancel`, { method: "POST" }),
  submitMsrp: (offerId: string, amount: string, evidenceRef: string) =>
    request<S["PriceIdResponse"]>(`${base}/msrp`, { method: "POST", body: { offerId, amount: usd(amount), evidenceRef } }),
  verifyMsrp: (priceId: string, approve: boolean, reason?: string) =>
    request<void>(`${base}/msrp/${priceId}/verify`, { method: "POST", body: { approve, reason } }),
  strikeEvidence: (offerId: string) => request<PriceStrikeEvidence>(`${base}/offers/${encodeURIComponent(offerId)}/strike-evidence`),
  approvals: (page: number, size = 20) => request<S["PageResultPriceApprovalItem"]>(`${base}/approvals?page=${page}&size=${size}`),
  decide: (changeRequestId: string, approve: boolean, reason?: string) =>
    request<void>(`${base}/approvals/${changeRequestId}`, { method: "POST", body: { approve, reason } }),
  guardrails: () => request<PriceGuardrailItem[]>(`${base}/guardrails`),
  saveGuardrail: (body: PriceGuardrailRequest) => request<void>(`${base}/guardrails`, { method: "PUT", body }),
};

export const PRICE_TYPE_LABEL: Record<string, string> = { REGULAR: "标准售价", SALE: "限时价", MSRP: "MSRP", COST: "成本价" };

export const HIT_LABEL: Record<string, string> = {
  BELOW_MIN: "低于最低价",
  ABOVE_MAX: "高于最高价",
  DROP_OVER_LIMIT: "降幅超限",
  RISE_OVER_LIMIT: "涨幅超限",
  BELOW_COST: "低于成本",
  MARGIN_TOO_LOW: "毛利过低",
};

export const STRIKE_LABEL: Record<string, string> = { WAS_PRICE: "Was（前期价）", MSRP: "MSRP", NONE: "不展示" };

export function money(m?: { amount?: string } | null): string {
  return m?.amount ? `$${m.amount}` : "—";
}

export function time(v?: string | null): string {
  return v ? new Date(v).toLocaleString("zh-CN") : "—";
}

/** datetime-local 输入（本地时间）→ ISO UTC；空为 undefined。 */
export function toIso(local?: string): string | undefined {
  return local ? new Date(local).toISOString() : undefined;
}
