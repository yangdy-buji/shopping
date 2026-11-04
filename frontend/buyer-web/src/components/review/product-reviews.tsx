"use client";

import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { GENERIC_ERROR } from "@/lib/copy";
import {
  REPORT_REASONS,
  averageText,
  disclosures,
  reviewApi,
  reviewDate,
  starPercent,
  type RatingSummary,
  type ReviewFilter,
  type ReviewItem,
  type ReviewSort,
} from "@/lib/reviews";

/** 星级（只读）：读屏读出“4.5 out of 5 stars”。 */
export function Stars({ value, size = "text-base" }: { value: number; size?: string }) {
  const full = Math.round(value);
  return (
    <span className={`${size} text-star`} aria-label={`${value.toFixed(1)} out of 5 stars`} role="img">
      {"★".repeat(full)}
      <span className="text-line">{"★".repeat(Math.max(0, 5 - full))}</span>
    </span>
  );
}

/** 标题下的评分摘要：没有评价时不显示（不展示 0 分）。 */
export function RatingBadge({ summary }: { summary?: RatingSummary | null }) {
  if (!summary?.count) return null;
  return (
    <a href="#reviews" className="flex items-center gap-2 text-sm" data-testid="rating-badge">
      <Stars value={Number(summary.average ?? 0)} />
      <span>{averageText(summary)}</span>
      <span className="text-ink-muted underline">
        {summary.count} {summary.count === 1 ? "rating" : "ratings"}
      </span>
    </a>
  );
}

/**
 * 详情页评价区（买家端 #4；设计“展示”：平均分一位小数、星级分布、评价数；默认最新，可按最有帮助排序与按星级筛选；“已验证购买”；昵称脱敏）。
 * 评分按款（family）汇总，可切换“只看此规格”。差评不隐藏、不降权：筛选与排序只由买家自己选择。激励 / 员工 / 关联方评价逐条标注。
 */
export function ProductReviews({
  familyId,
  productId,
  initialSummary,
}: {
  familyId: string;
  productId?: string;
  initialSummary: RatingSummary | null;
}) {
  const [summary, setSummary] = useState<RatingSummary | null>(initialSummary);
  const [filter, setFilter] = useState<ReviewFilter>({ sort: "NEWEST", page: 1 });
  const [items, setItems] = useState<ReviewItem[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    const append = (filter.page ?? 1) > 1;
    reviewApi.list(familyId, filter).then(
      (page) => {
        if (!alive) return;
        setItems((prev) => (append ? [...prev, ...(page.items ?? [])] : (page.items ?? [])));
        setTotal(page.total ?? 0);
        setError(null);
        setLoading(false);
      },
      (e) => {
        if (!alive) return;
        setError(errorMessage(e, GENERIC_ERROR));
        setLoading(false);
      },
    );
    return () => {
      alive = false;
    };
  }, [familyId, filter]);

  useEffect(() => {
    if (initialSummary) return;
    reviewApi
      .summary(familyId)
      .then(setSummary)
      .catch(() => undefined);
  }, [familyId, initialSummary]);

  const change = (patch: Partial<ReviewFilter>) => {
    setLoading(true);
    setFilter((f) => ({ ...f, ...patch, page: 1 }));
  };

  const act = async (fn: () => Promise<unknown>, done: string) => {
    setNotice(null);
    try {
      await fn();
      setNotice(done);
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) {
        setNotice("Please sign in first.");
      } else {
        setNotice(errorMessage(e, GENERIC_ERROR));
      }
    }
  };

  return (
    <section id="reviews" aria-labelledby="reviews-h" className="space-y-6 border-t border-line pt-8">
      <h2 id="reviews-h" className="text-xl font-semibold">
        Customer reviews
      </h2>
      {!summary?.count ? (
        <p className="text-ink-muted">
          No reviews yet. Reviews are written by customers who bought this product.
        </p>
      ) : (
        <div className="grid gap-8 md:grid-cols-[16rem_1fr]">
          <div className="space-y-3" data-testid="rating-summary">
            <div className="flex items-center gap-2">
              <Stars value={Number(summary.average ?? 0)} size="text-xl" />
              <span className="text-lg font-semibold">{averageText(summary)} out of 5</span>
            </div>
            <p className="text-sm text-ink-muted">
              {summary.count} global {summary.count === 1 ? "rating" : "ratings"}
            </p>
            <ul className="space-y-1">
              {[5, 4, 3, 2, 1].map((star) => (
                <li key={star}>
                  <button
                    type="button"
                    className="flex w-full items-center gap-2 text-sm hover:underline"
                    aria-pressed={filter.star === star}
                    onClick={() => change({ star: filter.star === star ? undefined : star })}
                  >
                    <span className="w-12 text-left">{star} star</span>
                    <span className="h-3 flex-1 overflow-hidden rounded bg-surface-muted">
                      <span
                        className="block h-full bg-star"
                        style={{ width: `${starPercent(summary, star)}%` }}
                      />
                    </span>
                    <span className="w-10 text-right">{starPercent(summary, star)}%</span>
                  </button>
                </li>
              ))}
            </ul>
          </div>
          <div className="space-y-4">
            <div className="flex flex-wrap items-center gap-4 text-sm">
              <label className="flex items-center gap-2">
                Sort by
                <select
                  className="rounded border border-line px-2 py-1"
                  value={filter.sort}
                  onChange={(e) => change({ sort: e.target.value as ReviewSort })}
                >
                  <option value="NEWEST">Most recent</option>
                  <option value="MOST_HELPFUL">Most helpful</option>
                </select>
              </label>
              <label className="flex items-center gap-2">
                <input
                  type="checkbox"
                  checked={!!filter.withMedia}
                  onChange={(e) => change({ withMedia: e.target.checked })}
                />
                With photos
              </label>
              {productId && (
                <label className="flex items-center gap-2">
                  <input
                    type="checkbox"
                    checked={!!filter.productId}
                    onChange={(e) => change({ productId: e.target.checked ? productId : undefined })}
                  />
                  This option only
                </label>
              )}
              {filter.star && (
                <button type="button" className="underline" onClick={() => change({ star: undefined })}>
                  Clear {filter.star}-star filter
                </button>
              )}
            </div>
            {notice && (
              <p role="status" className="text-sm text-ink-muted">
                {notice}
              </p>
            )}
            {error && (
              <p role="alert" className="text-sm text-danger-600">
                {error}
              </p>
            )}
            {!loading && items.length === 0 && !error && (
              <p className="text-ink-muted">No reviews match these filters.</p>
            )}
            <ol className="space-y-6">
              {items.map((r) => (
                <li key={r.reviewId} className="space-y-2 border-b border-line pb-6" data-testid="review">
                  <ReviewBody r={r} />
                  <div className="flex flex-wrap items-center gap-4 text-sm">
                    {(r.helpfulCount ?? 0) > 0 && (
                      <span className="text-ink-muted">
                        {r.helpfulCount} {r.helpfulCount === 1 ? "person" : "people"} found this helpful
                      </span>
                    )}
                    <button
                      type="button"
                      className="rounded border border-line px-3 py-1"
                      onClick={() => act(() => reviewApi.helpful(r.reviewId ?? ""), "Thank you for your feedback.")}
                    >
                      Helpful
                    </button>
                    <ReportButton onReport={(reason) => act(() => reviewApi.report(r.reviewId ?? "", reason), "Thanks. We'll review this report.")} />
                  </div>
                </li>
              ))}
            </ol>
            {items.length < total && (
              <Button
                variant="secondary"
                loading={loading}
                onClick={() => {
                  setLoading(true);
                  setFilter((f) => ({ ...f, page: (f.page ?? 1) + 1 }));
                }}
              >
                Show more reviews
              </Button>
            )}
          </div>
        </div>
      )}
    </section>
  );
}

function ReviewBody({ r }: { r: ReviewItem }) {
  return (
    <div className="space-y-2">
      <p className="text-sm font-medium">{r.nickname}</p>
      <div className="flex flex-wrap items-center gap-2 text-sm">
        {r.rating != null && <Stars value={r.rating} />}
        {r.verifiedPurchase && <span className="font-medium text-warning-700">Verified Purchase</span>}
        {r.edited && <span className="text-ink-muted">(Edited)</span>}
      </div>
      <p className="text-xs text-ink-muted">
        Reviewed on {reviewDate(r.publishedAt)}
        {r.variantText ? ` · ${r.variantText}` : ""}
      </p>
      {disclosures(r).map((d) => (
        <p key={d} className="text-xs font-medium text-ink-muted" data-testid="disclosure">
          {d}
        </p>
      ))}
      <p className="whitespace-pre-line">{r.content}</p>
      {(r.images ?? []).length > 0 && (
        <div className="flex flex-wrap gap-2">
          {r.images!.map((src) => (
            // eslint-disable-next-line @next/next/no-img-element -- 审核后公开的用户图片，尺寸不定
            <img key={src} src={src} alt="Customer photo" className="h-24 w-24 rounded object-cover" loading="lazy" />
          ))}
        </div>
      )}
      {r.followUp && (
        <div className="ml-4 border-l-2 border-line pl-4">
          <p className="text-xs font-medium text-ink-muted">Follow-up · {reviewDate(r.followUp.publishedAt)}</p>
          <p className="whitespace-pre-line">{r.followUp.content}</p>
        </div>
      )}
      {r.sellerReply && (
        <div className="ml-4 rounded bg-surface-muted p-3 text-sm">
          <p className="font-medium">Response from the seller</p>
          <p className="whitespace-pre-line">{r.sellerReply}</p>
        </div>
      )}
    </div>
  );
}

function ReportButton({ onReport }: { onReport: (reason: string) => void }) {
  const [open, setOpen] = useState(false);
  const [reason, setReason] = useState(REPORT_REASONS[0].value);
  if (!open) {
    return (
      <button type="button" className="text-ink-muted underline" onClick={() => setOpen(true)}>
        Report
      </button>
    );
  }
  return (
    <span className="flex items-center gap-2">
      <select
        aria-label="Report reason"
        className="rounded border border-line px-2 py-1"
        value={reason}
        onChange={(e) => setReason(e.target.value)}
      >
        {REPORT_REASONS.map((r) => (
          <option key={r.value} value={r.value}>
            {r.label}
          </option>
        ))}
      </select>
      <button
        type="button"
        className="underline"
        onClick={() => {
          onReport(reason);
          setOpen(false);
        }}
      >
        Submit report
      </button>
    </span>
  );
}
