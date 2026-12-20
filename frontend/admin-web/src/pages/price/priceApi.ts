import { moneyText } from "../../site";
import { newIdempotencyKey, request, type AdminComponents, type Money } from "@yuanyuan/api-client";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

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

/** 价格管理与价格治理接口（员工以自营商家视角）。改价的 requestId 每次提交新生成，是后端幂等键。 */
export const priceApi = {
  offer: (offerId: string) => request<PriceOfferOverview>(`${base}/offers/${encodeURIComponent(offerId)}`),
  logs: (offerId: string, page: number, size = 20) =>
    request<S["PageResultPriceLogItem"]>(`${base}/offers/${encodeURIComponent(offerId)}/logs?page=${page}&size=${size}`),
  /** 改价：amount 为金额对象，币种由页面按站点币种给（siteCurrency，中国站人民币）。 */
  change: (offerId: string, type: PriceType, amount: Money, startAt?: string, endAt?: string, reason?: string) =>
    request<PriceChangeResult>(`${base}/changes`, {
      method: "POST",
      body: { requestId: newIdempotencyKey(), reason, items: [{ offerId, type, amount, startAt, endAt }] },
    }),
  confirm: (requestId: string) => request<PriceChangeResult>(`${base}/changes/${encodeURIComponent(requestId)}/confirm`, { method: "POST" }),
  cancelSale: (priceId: string) => request<void>(`${base}/sales/${priceId}/cancel`, { method: "POST" }),
  submitMsrp: (offerId: string, amount: Money, evidenceRef: string) =>
    request<S["PriceIdResponse"]>(`${base}/msrp`, { method: "POST", body: { offerId, amount, evidenceRef } }),
  /** MSRP 依据文件：预签名 PUT 上传到私有前缀，返回填进 evidenceRef 的文件键（变更 iteration-5 #542）。 */
  uploadMsrpEvidence: async (offerId: string, file: File): Promise<string> => {
    const t = await request<S["PriceMsrpEvidenceTicket"]>(`${base}/msrp/evidence-uploads`, {
      method: "POST",
      body: { offerId, contentType: file.type, contentLength: file.size },
    });
    const res = await fetch(t.uploadUrl ?? "", { method: "PUT", body: file, headers: { "Content-Type": file.type } });
    if (!res.ok) throw new Error(`upload failed: ${res.status}`);
    return t.fileKey!;
  },
  /** 查看依据文件（10 分钟签名地址，记审计）。 */
  msrpEvidenceUrl: (priceId: string, fileKey: string) =>
    request<S["PriceMsrpEvidenceUrl"]>(`${base}/msrp/${priceId}/evidence-url`, { method: "POST", body: { fileKey } }),
  verifyMsrp: (priceId: string, approve: boolean, reason?: string) =>
    request<void>(`${base}/msrp/${priceId}/verify`, { method: "POST", body: { approve, reason } }),
  strikeEvidence: (offerId: string) => request<PriceStrikeEvidence>(`${base}/offers/${encodeURIComponent(offerId)}/strike-evidence`),
  approvals: (page: number, size = 20) => request<S["PageResultPriceApprovalItem"]>(`${base}/approvals?page=${page}&size=${size}`),
  decide: (changeRequestId: string, approve: boolean, reason?: string) =>
    request<void>(`${base}/approvals/${changeRequestId}`, { method: "POST", body: { approve, reason } }),
  guardrails: () => request<PriceGuardrailItem[]>(`${base}/guardrails`),
  saveGuardrail: (body: PriceGuardrailRequest) => request<void>(`${base}/guardrails`, { method: "PUT", body }),
};

export const PRICE_TYPE_LABEL: Record<string, string> = { REGULAR: t("标准售价"), SALE: t("限时价"), MSRP: "MSRP", COST: t("成本价") };

export const HIT_LABEL: Record<string, string> = {
  BELOW_MIN: t("低于最低价"),
  ABOVE_MAX: t("高于最高价"),
  DROP_OVER_LIMIT: t("降幅超限"),
  RISE_OVER_LIMIT: t("涨幅超限"),
  BELOW_COST: t("低于成本"),
  MARGIN_TOO_LOW: t("毛利过低"),
};

/** 改价来源（ChangeSource）；改价记录与审批走字典显示（变更 iteration-5 #758）。 */
export const CHANGE_SOURCE_LABEL: Record<string, string> = {
  FORM: t("后台表单"),
  AGENT: t("站内助手"),
  BATCH: t("批量改价"),
  SCHEDULE: t("定时生效"),
};

/** 系统写入改价记录的固定原因（PriceScheduleService、PriceChangeService、PriceAdminService）；运营填写的原因原样显示。 */
export const SYSTEM_PRICE_REASON: Record<string, string> = {
  "scheduled price started": t("定时价格生效"),
  "sale ended": t("限时价结束"),
  "sale canceled": t("限时价取消"),
  "MSRP verified": t("MSRP 核实通过"),
};

export const priceReasonText = (v?: string | null) => (!v ? "—" : (SYSTEM_PRICE_REASON[v] ?? v));

export const STRIKE_LABEL: Record<string, string> = { WAS_PRICE: t("Was（前期价）"), MSRP: "MSRP", NONE: t("不展示") };

export const money = (m?: { amount?: string; currency?: string } | null): string => moneyText(m);

export function time(v?: string | null): string {
  return v ? formatSiteTime(v) : "—";
}

/** datetime-local 输入（本地时间）→ ISO UTC；空为 undefined。 */
export function toIso(local?: string): string | undefined {
  return local ? new Date(local).toISOString() : undefined;
}
