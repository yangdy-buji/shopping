import { request, type BuyerComponents } from "@yuanyuan/api-client";
import { serverFetchPublic } from "./api";

type S = BuyerComponents["schemas"];
export type ReviewItem = S["ReviewItem"];
export type ReviewPage = S["ReviewPage"];
export type RatingSummary = S["RatingSummaryView"];
export type PendingReviewItem = S["PendingItem"];
export type MyReview = S["MyReview"];
export type MyReviewPage = S["MyReviewPage"];

export type ReviewSort = "NEWEST" | "MOST_HELPFUL";

export interface ReviewFilter {
  star?: number;
  withMedia?: boolean;
  productId?: string;
  sort?: ReviewSort;
  page?: number;
}

export const REPORT_REASONS: { value: string; label: string }[] = [
  { value: "OFFENSIVE", label: "Offensive or abusive" },
  { value: "PERSONAL_INFO", label: "Contains personal information" },
  { value: "NOT_ABOUT_PRODUCT", label: "Not about this product" },
  { value: "FAKE", label: "Fake or paid review" },
  { value: "SPAM", label: "Spam or advertising" },
  { value: "OTHER", label: "Something else" },
];

const BUYER = "/api/buyer/v1";

export function reviewsQuery(f: ReviewFilter): string {
  const q = new URLSearchParams();
  if (f.star) q.set("star", String(f.star));
  if (f.withMedia) q.set("withMedia", "true");
  if (f.productId) q.set("productId", f.productId);
  q.set("sort", f.sort ?? "NEWEST");
  q.set("page", String(f.page ?? 1));
  q.set("size", "10");
  return q.toString();
}

/** 评价（买家端 #4 评价区、我的评价；迭代 5 切片 5B）。id 一律字符串。 */
export const reviewApi = {
  list: (familyId: string, f: ReviewFilter) =>
    request<ReviewPage>(`${BUYER}/product-families/${familyId}/reviews?${reviewsQuery(f)}`),
  summary: (familyId: string) => request<RatingSummary>(`${BUYER}/product-families/${familyId}/rating-summary`),
  pending: () => request<PendingReviewItem[]>(`${BUYER}/reviews/pending`),
  mine: (page = 1) => request<MyReviewPage>(`${BUYER}/reviews/mine?page=${page}&size=20`),
  submit: (body: { itemId: string; rating: number; content: string; imageKeys: string[] }) =>
    request<S["SubmitReviewResponse"]>(`${BUYER}/reviews`, { method: "POST", body }),
  followUp: (body: { itemId: string; content: string; imageKeys: string[] }) =>
    request<S["SubmitReviewResponse"]>(`${BUYER}/reviews/follow-ups`, { method: "POST", body }),
  remove: (reviewId: string) => request<void>(`${BUYER}/reviews/${reviewId}`, { method: "DELETE" }),
  helpful: (reviewId: string) => request<void>(`${BUYER}/reviews/${reviewId}/helpful`, { method: "POST" }),
  report: (reviewId: string, reason: string) =>
    request<void>(`${BUYER}/reviews/${reviewId}/report`, { method: "POST", body: { reason } }),
  invitations: () => request<S["InvitationSetting"]>(`${BUYER}/reviews/invitations`),
  optOut: () => request<S["InvitationSetting"]>(`${BUYER}/reviews/invitations/opt-out`, { method: "POST" }),
  optOutByToken: (token: string) =>
    request<S["InvitationSetting"]>(`${BUYER}/reviews/invitations/opt-out-by-token`, {
      method: "POST",
      body: { token },
    }),
  /** 预签名直传（私有；审核通过后才公开）。返回提交时使用的 key。 */
  upload: async (file: File): Promise<string> => {
    const t = await request<S["UploadResponse"]>(`${BUYER}/reviews/media-uploads`, {
      method: "POST",
      body: { contentType: file.type, contentLength: file.size },
    });
    const res = await fetch(t.uploadUrl ?? "", { method: "PUT", body: file, headers: { "Content-Type": file.type } });
    if (!res.ok) throw new Error("Upload failed. Please try again.");
    return t.key ?? "";
  },
};

/** 服务端取款级评分汇总（详情页 JSON-LD 与评价区首屏）；失败返回 null，不影响详情页。 */
export async function fetchRatingSummary(familyId: string): Promise<RatingSummary | null> {
  try {
    return await serverFetchPublic<RatingSummary>(`${BUYER}/product-families/${familyId}/rating-summary`, {
      cache: "no-store",
    });
  } catch {
    return null;
  }
}

/**
 * schema.org AggregateRating：只在有真实评价时输出（Google 结构化数据要求，评价数为 0 时不能输出）。
 * ratingValue 用后端保留一位小数的平均分。
 */
export function aggregateRatingLd(summary: RatingSummary | null | undefined): Record<string, unknown> | undefined {
  if (!summary || !summary.count || summary.count <= 0 || summary.average == null) return undefined;
  return {
    "@type": "AggregateRating",
    ratingValue: Number(summary.average).toFixed(1),
    reviewCount: summary.count,
    bestRating: 5,
    worstRating: 1,
  };
}

/** 平均分展示（一位小数）。 */
export function averageText(summary: RatingSummary | null | undefined): string {
  return summary?.average == null ? "" : Number(summary.average).toFixed(1);
}

/** 星级分布百分比（整数，四舍五入）。 */
export function starPercent(summary: RatingSummary | null | undefined, star: number): number {
  const count = summary?.count ?? 0;
  const n = (summary?.starCounts as Record<string, number> | undefined)?.[String(star)] ?? 0;
  return count > 0 ? Math.round((n * 100) / count) : 0;
}

/** 披露标注（FTC 16 CFR 465 / 背书指南）：激励评价、员工、关联方。 */
export function disclosures(r: Pick<ReviewItem, "incentivized" | "authorRelation">): string[] {
  const out: string[] = [];
  if (r.authorRelation === "EMPLOYEE") out.push("Employee review");
  if (r.authorRelation === "AFFILIATE") out.push("Written by an affiliate of the seller");
  if (r.incentivized) out.push("Incentivized review: the reviewer received this product free or at a discount");
  return out;
}

export function reviewStatusText(status?: string): string {
  switch (status) {
    case "PUBLISHED":
      return "Published";
    case "PENDING":
      return "Under review";
    case "REJECTED":
      return "Not published";
    default:
      return status ?? "";
  }
}

const REJECT_TEXT: Record<string, string> = {
  PERSONAL_INFO: "It contains personal information such as a phone number, email or address.",
  PROFANITY: "It contains profanity or abusive language.",
  LINK_OR_AD: "It contains links or advertising.",
  NOT_ABOUT_PRODUCT: "It isn't about the product.",
  FAKE_OR_PAID: "It appears to be fake or paid for.",
  ILLEGAL: "It contains illegal content.",
  SPAM: "It looks like spam.",
  OTHER: "It doesn't follow our review guidelines.",
};

export function rejectReasonText(code?: string | null): string {
  return code ? (REJECT_TEXT[code] ?? REJECT_TEXT.OTHER) : "";
}

export function reviewDate(iso?: string): string {
  if (!iso) return "";
  return new Intl.DateTimeFormat("en-US", {
    timeZone: "America/Los_Angeles",
    month: "short",
    day: "numeric",
    year: "numeric",
  }).format(new Date(iso));
}
