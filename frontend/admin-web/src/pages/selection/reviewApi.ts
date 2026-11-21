import { newIdempotencyKey, request } from "@yuanyuan/api-client";

/*
 * 上架后复盘与 AI 采纳率、命中率（平台 SPI 计划 X4，SelectionReviewAdminController；嵌套记录见 SelectionReviewApi）。
 * 按后端记录类手写（同 selectionApi.ts）：雪花 id 为字符串，Instant / LocalDate 为字符串，BigDecimal 为数字；metricsJson、actionResultJson 是 JSON 字符串。
 */

/** D7 / D14 / D30 / Mn（第 n × 30 天）。 */
export type ReviewPeriod = string;

/** BOOST 加推 / KEEP 维持 / ADJUST 调整 / WATCH 观察 / DELIST 建议下架。 */
export type ReviewRecommendation = "BOOST" | "KEEP" | "ADJUST" | "WATCH" | "DELIST";

export interface ReviewAdjustments {
  title?: string | null;
  imageHint?: string | null;
  priceHint?: string | null;
}

export interface ReviewView {
  reviewId: string;
  listingId: string;
  decisionId: string;
  offerId: string;
  productId: string;
  title?: string | null;
  imageUrl?: string | null;
  period: ReviewPeriod;
  periodDays: number;
  windowFrom?: string | null;
  windowTo?: string | null;
  bizDate: string;
  metricsJson: string;
  /** ABOVE / WITHIN / BELOW / NO_EXPECTATION */
  verdict: string;
  /** OK / NOT_GENERATED */
  aiStatus: string;
  /** 护栏后的 AI 建议；AI 未生成为空 */
  aiRecommendation?: ReviewRecommendation | string | null;
  aiRaw?: string | null;
  /** DELIST_CONDITION_UNMET / NO_EXPOSURE / INSUFFICIENT_DATA */
  guardCode?: string | null;
  delistConditions: string[];
  reasons: string[];
  adjustments?: ReviewAdjustments | null;
  /** ADOPTED / DECLINED */
  humanAction?: string | null;
  /** DONE / FAILED / RECORDED */
  actionStatus?: string | null;
  actionResultJson?: string | null;
  actionNote?: string | null;
  actedBy?: string | null;
  actedAt?: string | null;
  /** MET / MISSED / DELISTED / NO_EXPECTATION */
  outcomeLabel?: string | null;
  /** 调整主图时可选的商品图片（详情才有） */
  imageOptions: string[];
  createdAt?: string | null;
  /** 采纳下架已提交、在「待我处理」等批准的收件箱条目 */
  pendingInboxItemId?: string | null;
}

export interface ReviewList {
  /** selection.enabled 与 selection.review 都打开 */
  enabled: boolean;
  items: ReviewView[];
}

export interface ActRequest {
  adopt: boolean;
  note?: string | null;
  title?: string | null;
  mainImageUrl?: string | null;
}

export interface MonthStats {
  month: string;
  /** LISTING / REVIEW */
  kind: string;
  recommendation: string;
  total: number;
  acted: number;
  adopted: number;
  adoptionRate?: number | null;
  aiEvaluated: number;
  aiHits: number;
  aiHitRate?: number | null;
  humanEvaluated: number;
  humanHits: number;
  humanHitRate?: number | null;
}

export interface SourceReliability {
  sourceCode: string;
  evaluated: number;
  met: number;
  reliability?: number | null;
}

export interface AiStatsView {
  enabled: boolean;
  months: MonthStats[];
  sources: SourceReliability[];
}

/** metricsJson 解析后的形状（ReviewMetricsAssembler.toJson；字段都可能缺失）。 */
export interface ReviewMetrics {
  window?: { from?: string; to?: string; days?: number };
  sales?: { orders?: number; units?: number; revenue?: string; discount?: string; refunded?: string; chargebacks?: number };
  margin?: { basis?: string; amount?: string | null; rate?: string };
  traffic?: { clicks?: number; funnelAvailable?: boolean; note?: string };
  channels?: { source?: string; medium?: string | null; campaign?: string | null; content?: string | null; postVariant?: boolean; orders?: string; revenue?: string }[];
  aftersale?: { aftersales?: number; returns?: number; notReceived?: number; disputes?: number; refunded?: string; returnRate?: string; disputeRate?: string };
  rating?: { average?: string | null; count?: number; note?: string };
  supply?: {
    available?: number;
    stockKnown?: boolean;
    purchaseOrders?: number;
    stockouts?: number;
    claims?: number;
    purchasePaid?: string;
    purchaseUnits?: number;
    costChangeRatio?: string | null;
    oosDays?: number;
  };
  trend?: { direction?: string; recentDaily?: string; baseDaily?: string };
  expectation?: { sales30dLow?: string; sales30dHigh?: string; conversionLow?: string; conversionHigh?: string; windowLow?: string; windowHigh?: string; verdict?: string };
  peers?: { count?: number; medianUnits?: string | null };
  unavailable?: string[];
}

export function parseJson<T>(s?: string | null): T | null {
  if (!s) return null;
  try {
    return JSON.parse(s) as T;
  } catch {
    return null;
  }
}

const base = "/api/admin/v1/selection";

export const reviewApi = {
  list: (status: string, limit = 50) =>
    request<ReviewList>(`${base}/reviews?${new URLSearchParams({ status, limit: String(limit) }).toString()}`),
  get: (id: string) => request<ReviewView>(`${base}/reviews/${encodeURIComponent(id)}`),
  act: (id: string, body: ActRequest, idempotencyKey: string = newIdempotencyKey()) =>
    request<ReviewView>(`${base}/reviews/${encodeURIComponent(id)}/act`, { method: "POST", body, idempotencyKey }),
  aiStats: (months = 6) => request<AiStatsView>(`${base}/ai-stats?months=${months}`),
};
