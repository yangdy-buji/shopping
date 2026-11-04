"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { GENERIC_ERROR } from "@/lib/copy";
import {
  rejectReasonText,
  reviewApi,
  reviewDate,
  reviewStatusText,
  type MyReview,
  type PendingReviewItem,
} from "@/lib/reviews";
import { Stars } from "./product-reviews";

const MAX_IMAGES = 6;
const IMAGE_TYPES = ["image/jpeg", "image/png", "image/webp"];

/**
 * 我的评价（买家端“待评价 / 我的评价”；迭代 5 切片 5B）：待评价的订单行（同款已评价时为“更新评价”、可追评一次）、
 * 写评价（星级、正文、最多 6 张图片，图片审核通过后才公开）、我的评价与审核状态（未通过显示原因）、删除、邀评邮件设置。
 * 评价规则写明：所有真实评价都欢迎，好评差评一视同仁，我们不为评价提供任何报酬。
 */
export function MyReviews({ order }: { order?: string }) {
  const [pending, setPending] = useState<PendingReviewItem[] | null>(null);
  const [mine, setMine] = useState<MyReview[]>([]);
  const [optedOut, setOptedOut] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [open, setOpen] = useState<{ itemId: string; followUp: boolean } | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const load = useCallback(
    () =>
      Promise.all([reviewApi.pending(), reviewApi.mine(), reviewApi.invitations()]).then(([p, m, inv]) => {
        const sorted = order ? [...p].sort((a, b) => Number(b.orderNo === order) - Number(a.orderNo === order)) : p;
        setPending(sorted);
        setMine(m.items ?? []);
        setOptedOut(!!inv.optedOut);
        setError(null);
      }, setError),
    [order],
  );

  useEffect(() => {
    void load();
  }, [load]);

  if (error) return <ErrorState error={error} onRetry={load} />;
  if (!pending) return <PageSkeleton />;

  return (
    <div className="space-y-10">
      <header className="space-y-2">
        <h1 className="text-2xl font-semibold">Your reviews</h1>
        <p className="text-sm text-ink-muted">
          Honest reviews help other shoppers. Positive or negative, all genuine reviews are welcome, and we never pay or
          reward anyone for a review. Reviews are checked against our review guidelines before they appear; the star
          rating never affects that check.
        </p>
      </header>
      {notice && (
        <p role="status" className="rounded border border-line p-3 text-sm">
          {notice}
        </p>
      )}

      <section aria-labelledby="to-review-h" className="space-y-4">
        <h2 id="to-review-h" className="text-lg font-semibold">
          Review your purchases
        </h2>
        {pending.length === 0 ? (
          <EmptyState title="Nothing to review right now" description="Items appear here after your order is completed." />
        ) : (
          <ul className="space-y-4">
            {pending.map((p) => (
              <li key={p.itemId} className="space-y-3 rounded-lg border border-line p-4" data-testid="pending-item">
                <div className="flex gap-4">
                  {p.image && (
                    // eslint-disable-next-line @next/next/no-img-element -- 订单快照图片
                    <img src={p.image} alt="" className="h-16 w-16 rounded object-cover" />
                  )}
                  <div className="flex-1 text-sm">
                    <p className="font-medium">{p.title}</p>
                    {p.variantText && <p className="text-ink-muted">{p.variantText}</p>}
                    <p className="text-ink-muted">
                      Order {p.orderNo} · review by {reviewDate(p.expiresAt)}
                    </p>
                  </div>
                </div>
                <div className="flex flex-wrap gap-2">
                  <Button variant="secondary" onClick={() => setOpen({ itemId: p.itemId ?? "", followUp: false })}>
                    {p.reviewedReviewId ? "Update your review" : "Write a review"}
                  </Button>
                  {p.canFollowUp && (
                    <Button variant="secondary" onClick={() => setOpen({ itemId: p.itemId ?? "", followUp: true })}>
                      Add a follow-up
                    </Button>
                  )}
                </div>
                {open && open.itemId === p.itemId && (
                  <ReviewForm
                    itemId={p.itemId ?? ""}
                    followUp={open.followUp}
                    onDone={(status) => {
                      setOpen(null);
                      setNotice(
                        status === "PUBLISHED"
                          ? "Thanks! Your review is published. Photos appear after they are checked."
                          : "Thanks! Your review will appear after it is checked against our review guidelines.",
                      );
                      void load();
                    }}
                    onCancel={() => setOpen(null)}
                  />
                )}
              </li>
            ))}
          </ul>
        )}
      </section>

      <section aria-labelledby="mine-h" className="space-y-4">
        <h2 id="mine-h" className="text-lg font-semibold">
          Reviews you wrote
        </h2>
        {mine.length === 0 ? (
          <p className="text-sm text-ink-muted">You haven&apos;t written any reviews yet.</p>
        ) : (
          <ul className="space-y-4">
            {mine.map((r) => (
              <li key={r.reviewId} className="space-y-2 rounded-lg border border-line p-4 text-sm" data-testid="my-review">
                <p className="font-medium">
                  {r.title}
                  {r.followUp && <span className="ml-2 text-ink-muted">(follow-up)</span>}
                </p>
                <div className="flex items-center gap-2">
                  {r.rating != null && <Stars value={r.rating} />}
                  <span>{reviewStatusText(r.status)}</span>
                </div>
                {r.status === "REJECTED" && (
                  <p className="text-danger-600">Not published: {rejectReasonText(r.rejectReason)}</p>
                )}
                <p className="whitespace-pre-line">{r.content}</p>
                {(r.images ?? []).length > 0 && (
                  <ul className="flex gap-2">
                    {r.images!.map((m) => (
                      <li key={m.key} className="text-xs text-ink-muted">
                        {m.url && (
                          // eslint-disable-next-line @next/next/no-img-element -- 本人图片（待审核为短时签名地址）
                          <img src={m.url} alt="Your photo" className="h-16 w-16 rounded object-cover" />
                        )}
                        {m.status === "PENDING" ? "Being checked" : m.status === "REJECTED" ? "Not published" : ""}
                      </li>
                    ))}
                  </ul>
                )}
                {!r.followUp && (
                  <button
                    type="button"
                    className="text-ink-muted underline"
                    onClick={async () => {
                      if (!window.confirm("Delete this review? Its follow-up is deleted too.")) return;
                      try {
                        await reviewApi.remove(r.reviewId ?? "");
                        setNotice("Your review was deleted.");
                        void load();
                      } catch (e) {
                        setNotice(errorMessage(e, GENERIC_ERROR));
                      }
                    }}
                  >
                    Delete review
                  </button>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>

      <section aria-labelledby="inv-h" className="space-y-2 text-sm">
        <h2 id="inv-h" className="text-lg font-semibold">
          Review request emails
        </h2>
        {optedOut ? (
          <p data-testid="opted-out">
            You won&apos;t receive review request emails. Change this in{" "}
            <a href="/account/notifications" className="underline">
              email preferences
            </a>
            .
          </p>
        ) : (
          <div className="flex items-center gap-4">
            <p>We send one email per completed order asking for a review.</p>
            <Button
              variant="secondary"
              onClick={async () => {
                try {
                  await reviewApi.optOut();
                  setOptedOut(true);
                } catch (e) {
                  setNotice(errorMessage(e, GENERIC_ERROR));
                }
              }}
            >
              Stop review emails
            </Button>
          </div>
        )}
      </section>
    </div>
  );
}

export function ReviewForm({
  itemId,
  followUp,
  onDone,
  onCancel,
}: {
  itemId: string;
  followUp: boolean;
  onDone: (status?: string) => void;
  onCancel: () => void;
}) {
  const [rating, setRating] = useState(0);
  const [content, setContent] = useState("");
  const [keys, setKeys] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const addFiles = async (files: FileList | null) => {
    if (!files) return;
    setError(null);
    const list = Array.from(files).slice(0, MAX_IMAGES - keys.length);
    for (const f of list) {
      if (!IMAGE_TYPES.includes(f.type) || f.size > 10 * 1024 * 1024) {
        setError("Photos must be JPEG, PNG or WebP and 10 MB or smaller.");
        return;
      }
    }
    setBusy(true);
    try {
      const uploaded: string[] = [];
      for (const f of list) uploaded.push(await reviewApi.upload(f));
      setKeys((k) => [...k, ...uploaded]);
    } catch (e) {
      setError(errorMessage(e, GENERIC_ERROR));
    } finally {
      setBusy(false);
    }
  };

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!followUp && rating < 1) {
      setError("Choose a star rating.");
      return;
    }
    if (!content.trim()) {
      setError("Write your review.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const r = followUp
        ? await reviewApi.followUp({ itemId, content, imageKeys: keys })
        : await reviewApi.submit({ itemId, rating, content, imageKeys: keys });
      onDone(r.status);
    } catch (err) {
      setError(errorMessage(err, GENERIC_ERROR));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className="space-y-3" aria-label={followUp ? "Write a follow-up" : "Write a review"}>
      {!followUp && (
        <fieldset>
          <legend className="text-sm font-medium">Overall rating</legend>
          <div className="flex gap-1">
            {[1, 2, 3, 4, 5].map((n) => (
              <button
                key={n}
                type="button"
                aria-label={`${n} star${n > 1 ? "s" : ""}`}
                aria-pressed={rating === n}
                className={`text-2xl ${n <= rating ? "text-star" : "text-line"}`}
                onClick={() => setRating(n)}
              >
                ★
              </button>
            ))}
          </div>
        </fieldset>
      )}
      <label className="block text-sm font-medium">
        {followUp ? "Your follow-up" : "Your review"}
        <textarea
          className="mt-1 block w-full rounded border border-line p-2"
          rows={5}
          maxLength={4000}
          value={content}
          onChange={(e) => setContent(e.target.value)}
          placeholder="What did you like or dislike? Please don't include personal information."
        />
      </label>
      <label className="block text-sm">
        Add photos (up to {MAX_IMAGES})
        <input
          type="file"
          accept={IMAGE_TYPES.join(",")}
          multiple
          disabled={busy || keys.length >= MAX_IMAGES}
          onChange={(e) => addFiles(e.target.files)}
          className="mt-1 block"
        />
      </label>
      {keys.length > 0 && <p className="text-xs text-ink-muted">{keys.length} photo(s) added. Photos appear after they are checked.</p>}
      {error && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}
      <div className="flex gap-2">
        <Button type="submit" loading={busy}>
          Submit
        </Button>
        <Button type="button" variant="secondary" onClick={onCancel}>
          Cancel
        </Button>
      </div>
    </form>
  );
}
