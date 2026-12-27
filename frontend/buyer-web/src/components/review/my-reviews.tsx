"use client";

import { errorMessage } from "@yuanyuan/api-client";
import { useCallback, useEffect, useState } from "react";
import { useSiteCountry } from "@/components/site/site-params";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import {
  rejectReasonText,
  reviewApi,
  reviewDate,
  reviewStatusText,
  type MyReview,
  type PendingReviewItem,
} from "@/lib/reviews";
import { Stars } from "./product-reviews";
import { useTranslations } from "next-intl";
import { SizedImage } from "@/components/ui/sized-image";
import { shrinkUpload } from "@/lib/shrink-upload";

const MAX_IMAGES = 6;
const IMAGE_TYPES = ["image/jpeg", "image/png", "image/webp"];

/**
 * 我的评价（买家端“待评价 / 我的评价”；迭代 5 切片 5B）：待评价的订单行（同款已评价时为“更新评价”、可追评一次）、
 * 写评价（星级、正文、最多 6 张图片，图片审核通过后才公开）、我的评价与审核状态（未通过显示原因）、删除、邀评邮件设置。
 * 评价规则写明：所有真实评价都欢迎，好评差评一视同仁，我们不为评价提供任何报酬。
 */
export function MyReviews({ order }: { order?: string }) {
  const trv = useTranslations("lib.reviews");
  const tg = useTranslations("common");
  const t = useTranslations("review.myReviews");
  const chinaSite = useSiteCountry() === "CN";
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
        <h1 className="text-2xl font-semibold">{t("yourReviews")}</h1>
        <p className="text-sm text-ink-muted">{t("honestReviewsHelpOtherShoppers")}</p>
      </header>
      {notice && (
        <p role="status" className="vs-box p-3 text-sm">
          {notice}
        </p>
      )}

      <section aria-labelledby="to-review-h" className="space-y-4">
        <h2 id="to-review-h" className="text-lg font-semibold">{t("reviewYourPurchases")}</h2>
        {pending.length === 0 ? (
          <EmptyState title={t("nothingToReviewRightNow")} description={t("itemsAppearHereAfterYour")} />
        ) : (
          <ul className="space-y-4">
            {pending.map((p) => (
              <li key={p.itemId} className="space-y-3 vs-card p-4" data-testid="pending-item">
                <div className="flex gap-4">
                  {p.image && (
                    <SizedImage use="thumb" src={p.image} alt="" className="h-16 w-16 rounded object-cover" />
                  )}
                  <div className="flex-1 text-sm">
                    <p className="font-medium">{p.title}</p>
                    {p.variantText && <p className="text-ink-muted">{p.variantText}</p>}
                    <p className="text-ink-muted">{t("orderReviewBy", { orderNo: p.orderNo ?? "", expiresAt: reviewDate(p.expiresAt) })}
                    </p>
                  </div>
                </div>
                <div className="flex flex-wrap gap-2">
                  <Button variant="secondary" onClick={() => setOpen({ itemId: p.itemId ?? "", followUp: false })}>
                    {p.reviewedReviewId ? t("updateYourReview") : t("writeAReview")}
                  </Button>
                  {p.canFollowUp && (
                    <Button variant="secondary" onClick={() => setOpen({ itemId: p.itemId ?? "", followUp: true })}>{t("addAFollowUp")}</Button>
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
                          ? t("publishedNotice")
                          : t("pendingNotice"),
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
        <h2 id="mine-h" className="text-lg font-semibold">{t("reviewsYouWrote")}</h2>
        {mine.length === 0 ? (
          <p className="text-sm text-ink-muted">{t("youHaventWrittenAnyReviews")}</p>
        ) : (
          <ul className="space-y-4">
            {mine.map((r) => (
              <li key={r.reviewId} className="space-y-2 vs-card p-4 text-sm" data-testid="my-review">
                <p className="font-medium">
                  {r.title}
                  {r.followUp && <span className="ml-2 text-ink-muted">{t("followUp")}</span>}
                </p>
                <div className="flex items-center gap-2">
                  {r.rating != null && <Stars value={r.rating} />}
                  <span>{reviewStatusText(r.status, trv)}</span>
                </div>
                {r.status === "REJECTED" && (
                  <p className="text-danger-600">{t("notPublished", { rejectReason: rejectReasonText(r.rejectReason, trv) })}</p>
                )}
                <p className="whitespace-pre-line">{r.content}</p>
                {(r.images ?? []).length > 0 && (
                  <ul className="flex gap-2">
                    {r.images!.map((m) => (
                      <li key={m.key} className="text-xs text-ink-muted">
                        {m.url && (
                          // 本人图片：待审核的是短时签名地址，自动用原图
                          <SizedImage use="thumb" src={m.url} alt={t("yourPhoto")} className="h-16 w-16 rounded object-cover" />
                        )}
                        {m.status === "PENDING" ? t("beingChecked") : m.status === "REJECTED" ? t("notPublished2") : ""}
                      </li>
                    ))}
                  </ul>
                )}
                {!r.followUp && (
                  <button
                    type="button"
                    className="text-ink-muted underline"
                    onClick={async () => {
                      if (!window.confirm(t("confirmDelete"))) return;
                      try {
                        await reviewApi.remove(r.reviewId ?? "");
                        setNotice(t("deleted"));
                        void load();
                      } catch (e) {
                        setNotice(errorMessage(e, tg("genericError")));
                      }
                    }}
                  >{t("deleteReview")}</button>
                )}
              </li>
            ))}
          </ul>
        )}
      </section>

      {/* 中国站买家只有手机号，不发邀评邮件（cn-#76） */}
      {!chinaSite && (
      <section aria-labelledby="inv-h" className="space-y-2 text-sm">
        <h2 id="inv-h" className="text-lg font-semibold">{t("reviewRequestEmails")}</h2>
        {optedOut ? (
          <p data-testid="opted-out">{t.rich("youWontReceiveReviewRequest", { link: (chunks) => <a href="/account/notifications" className="underline">{chunks}</a> })}</p>
        ) : (
          <div className="flex items-center gap-4">
            <p>{t("weSendOneEmailPer")}</p>
            <Button
              variant="secondary"
              onClick={async () => {
                try {
                  await reviewApi.optOut();
                  setOptedOut(true);
                } catch (e) {
                  setNotice(errorMessage(e, tg("genericError")));
                }
              }}
            >{t("stopReviewEmails")}</Button>
          </div>
        )}
      </section>
      )}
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
  const tg = useTranslations("common");
  const t = useTranslations("review.myReviews");
  const [rating, setRating] = useState(0);
  const [content, setContent] = useState("");
  const [keys, setKeys] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const addFiles = async (files: FileList | null) => {
    if (!files) return;
    setError(null);
    const list = Array.from(files).slice(0, MAX_IMAGES - keys.length);
    setBusy(true);
    try {
      // 先压缩再检查大小：手机高像素照片原图常超过 10 MB，压缩后就能传（cn-#135）
      const photos: File[] = [];
      for (const original of list) {
        const f = IMAGE_TYPES.includes(original.type) ? await shrinkUpload(original) : original;
        if (!IMAGE_TYPES.includes(f.type) || f.size > 10 * 1024 * 1024) {
          setError(t("photoInvalid"));
          return;
        }
        photos.push(f);
      }
      const uploaded: string[] = [];
      for (const f of photos) uploaded.push(await reviewApi.upload(f));
      setKeys((k) => [...k, ...uploaded]);
    } catch (e) {
      setError(errorMessage(e, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!followUp && rating < 1) {
      setError(t("ratingRequired"));
      return;
    }
    if (!content.trim()) {
      setError(t("contentRequired"));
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
      setError(errorMessage(err, tg("genericError")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className="space-y-3" aria-label={followUp ? t("writeAFollowUp") : t("writeAReview")}>
      {!followUp && (
        <fieldset>
          <legend className="text-sm font-medium">{t("overallRating")}</legend>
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
        {followUp ? t("yourFollowUp") : t("yourReview")}
        <textarea
          className="mt-1 block w-full vs-field"
          rows={5}
          maxLength={4000}
          value={content}
          onChange={(e) => setContent(e.target.value)}
          placeholder={t("whatDidYouLikeOr")}
        />
      </label>
      <label className="block text-sm">{t("addPhotosUpTo", { MAX_IMAGES: String(MAX_IMAGES) })}<input
          type="file"
          accept={IMAGE_TYPES.join(",")}
          multiple
          disabled={busy || keys.length >= MAX_IMAGES}
          onChange={(e) => addFiles(e.target.files)}
          className="mt-1 block"
        />
      </label>
      {keys.length > 0 && <p className="text-xs text-ink-muted">{t("photoSAddedPhotosAppear", { length: String(keys.length) })}</p>}
      {error && (
        <p role="alert" className="text-sm text-danger-600">
          {error}
        </p>
      )}
      <div className="flex gap-2">
        <Button type="submit" loading={busy}>{t("submit")}</Button>
        <Button type="button" variant="secondary" onClick={onCancel}>{t("cancel")}</Button>
      </div>
    </form>
  );
}
