"use client";

import Link from "next/link";
import { ApiError } from "@yuanyuan/api-client";
import clsx from "clsx";
import { useEffect, useState } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
import { useRetry } from "@/lib/use-retry";
import {
  couponApi,
  couponCondition,
  couponErrorText,
  couponHeadline,
  expiryText,
  type BuyerCoupon,
  type ClaimableCoupon,
  type CouponPage,
  type CouponTab,
  type PromotionTag,
} from "@/lib/promotion";
import { useLocale, useTranslations } from "next-intl";
import type { Translator } from "@/i18n/types";

/** 券面卡片：面额、门槛、有效期与条款（领取与使用处都须可见：无现金价值、不可转让，见设计“合规注意·券的条款”）。 */
function CouponCard({
  headline,
  condition,
  meta,
  dimmed = false,
  children,
}: {
  headline: string;
  condition: string;
  meta: string;
  dimmed?: boolean;
  children?: React.ReactNode;
}) {
  return (
    <li className={clsx("flex items-center justify-between gap-4 vs-card p-4", dimmed && "opacity-60")}>
      <div className="space-y-1">
        <p className="text-lg font-semibold text-brand-700">{headline}</p>
        <p className="text-sm">{condition}</p>
        <p className="text-xs text-ink-muted">{meta}</p>
      </div>
      {children}
    </li>
  );
}


/**
 * 可领券列表：offerId 为空是领券中心，否则是商品页“可领的券”。领取后按钮变为“Claimed”；未登录领取提示登录。
 */
export function ClaimableCoupons({ offerId, compact = false }: { offerId?: string; compact?: boolean }) {
  const tg = useTranslations("common");
  const tr = useTranslations("promotion.coupons");
  const tp = useTranslations("lib.promotion");
  const [items, setItems] = useState<ClaimableCoupon[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);

  const [attempt, retry] = useRetry(() => setError(null));

  useEffect(() => {
    couponApi.claimable(offerId).then(setItems, setError);
  }, [offerId, attempt]);

  if (error && !items) return compact ? null : <ErrorState error={error} onRetry={retry} />;
  if (!items) return compact ? null : <PageSkeleton />;
  if (items.length === 0) {
    return compact ? null : <EmptyState title={tr("noCouponsRightNow")} description={tr("checkBackSoonForNew")} />;
  }

  const claim = async (templateId: string) => {
    setBusy(templateId);
    setMessage(null);
    try {
      await couponApi.claim(templateId);
      setItems((list) => (list ?? []).map((c) => (c.templateId === templateId ? { ...c, claimed: true } : c)));
      setMessage(tr("couponAdded"));
    } catch (e) {
      setMessage(e instanceof ApiError ? couponErrorText(e.code, e.message, tp) : tg("genericError"));
    } finally {
      setBusy(null);
    }
  };

  return (
    <section aria-labelledby={compact ? "pdp-coupons" : undefined} className="space-y-2">
      {compact && (
        <h2 id="pdp-coupons" className="text-sm font-semibold">{tr("coupons")}</h2>
      )}
      {message && (
        <p role="status" className="text-sm">
          {message}
        </p>
      )}
      <ul className="space-y-2">
        {items.map((c) => (
          <CouponCard
            key={c.templateId}
            headline={couponHeadline(c, tp)}
            condition={couponCondition(c, tp)}
            meta={`${c.validityText ?? ""} · ${tr("terms")}`}
          >
            <Button
              variant={c.claimed ? "secondary" : "primary"}
              disabled={c.claimed}
              loading={busy === c.templateId}
              onClick={() => claim(c.templateId ?? "")}
              aria-label={c.claimed ? tr("couponClaimed", { name: c.name ?? "" }) : tr("claimCoupon", { name: c.name ?? "" })}
            >
              {c.claimed ? tr("claimed") : tr("claim")}
            </Button>
          </CouponCard>
        ))}
      </ul>
    </section>
  );
}

/** 商品页活动标签（“Save $5 on $50+”“Free shipping on $35+”）。 */
export function PromotionTags({ offerId }: { offerId: string }) {
  const tr = useTranslations("promotion.coupons");
  const [tags, setTags] = useState<PromotionTag[]>([]);
  useEffect(() => {
    couponApi.tags([offerId]).then((r) => setTags(r[offerId] ?? []), () => setTags([]));
  }, [offerId]);
  if (tags.length === 0) return null;
  return (
    <ul aria-label={tr("promotions")} className="flex flex-wrap gap-2">
      {tags.map((t) => (
        <li key={t.promotionId} className="rounded border border-brand-600 px-2 py-1 text-xs font-medium text-brand-700">
          {/* 标签点进活动详情（C4-2c，cn-#45） */}
          {t.promotionId ? (
            <Link href={`/promotions/${t.promotionId}`} className="hover:underline">
              {t.text}
            </Link>
          ) : (
            t.text
          )}
        </li>
      ))}
    </ul>
  );
}

const TABS: readonly CouponTab[] = ["AVAILABLE", "USED", "EXPIRED"];

function statusLine(c: BuyerCoupon, tr: Translator<"promotion.coupons">, tp: Translator<"lib.promotion">, locale: string): string {
  if (c.status === "USED") return tr("usedOnOrder", { orderNo: c.usedOrderNo ?? "" }).trim();
  if (c.status === "LOCKED") return tr("lockedLine");
  return expiryText(c.validTo, tp, locale);
}

/** 我的优惠券：可用 / 已使用 / 已过期三个页签，主动兑换优惠码，即将过期（3 天内）标注。 */
export function MyCoupons() {
  const tg = useTranslations("common");
  const tr = useTranslations("promotion.coupons");
  const tp = useTranslations("lib.promotion");
  const locale = useLocale();
  const [tab, setTab] = useState<CouponTab>("AVAILABLE");
  const [page, setPage] = useState<CouponPage | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [code, setCode] = useState("");
  const [redeeming, setRedeeming] = useState(false);
  const [message, setMessage] = useState<string | null>(null);

  const [reload, setReload] = useState(0);
  const challenge = useChallenge();

  useEffect(() => {
    // 快速切换页签时丢弃旧页签晚到的响应
    let stale = false;
    couponApi.mine(tab).then(
      (p) => !stale && setPage(p),
      (e) => !stale && setError(e),
    );
    return () => {
      stale = true;
    };
  }, [tab, reload]);

  const show = (t: CouponTab) => {
    setPage(null);
    setError(null);
    if (t === tab) setReload((n) => n + 1);
    else setTab(t);
  };

  const redeem = async () => {
    setRedeeming(true);
    setMessage(null);
    try {
      const c = await couponApi.redeem(code.trim(), undefined, challenge.token);
      challenge.reset();
      setMessage(tr("redeemed", { name: c.name ?? "" }));
      setCode("");
      show("AVAILABLE");
    } catch (e) {
      if (challenge.handle(e)) {
        setMessage(tr("challengeRequired"));
        return;
      }
      setMessage(e instanceof ApiError ? couponErrorText(e.code, e.message, tp) : tg("genericError"));
    } finally {
      setRedeeming(false);
    }
  };

  return (
    <div className="space-y-6">
      <h1 className="text-2xl font-semibold">{tr("yourCoupons")}</h1>
      <form
        className="flex gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          if (code.trim()) redeem();
        }}
      >
        <input
          aria-label={tr("promoCode")}
          placeholder={tr("enterAPromoCode")}
          className="flex-1 vs-field"
          value={code}
          onChange={(e) => setCode(e.target.value)}
        />
        <Button
          type="submit"
          variant="secondary"
          disabled={code.trim() === "" || (challenge.required && !challenge.token)}
          loading={redeeming}
        >{tr("redeem")}</Button>
      </form>
      {challenge.widget}
      {message && (
        <p role="status" className="text-sm">
          {message}
        </p>
      )}
      <div role="tablist" aria-label={tr("couponStatus")} className="flex gap-4 border-b border-line">
        {TABS.map((t) => (
          <button
            key={t}
            role="tab"
            aria-selected={tab === t}
            className={clsx("pb-2 text-sm", tab === t ? "border-b-2 border-brand-600 font-semibold" : "text-ink-muted")}
            onClick={() => show(t)}
          >
            {tr(`tabs.${t}`)}
          </button>
        ))}
      </div>
      {error && !page ? (
        <ErrorState error={error} onRetry={() => show(tab)} />
      ) : !page ? (
        <PageSkeleton />
      ) : (page.items ?? []).length === 0 ? (
        <EmptyState title={tr("noCouponsHere")} description={tab === "AVAILABLE" ? tr("claimCouponsFromTheCoupon") : ""} />
      ) : (
        <ul className="space-y-2">
          {(page.items ?? []).map((c) => (
            <CouponCard
              key={c.couponId}
              headline={couponHeadline(c, tp)}
              condition={`${couponCondition(c, tp)} · ${c.scopeText ?? ""}`}
              meta={`${statusLine(c, tr, tp, locale)} · ${c.purpose === "COMPENSATION" ? tr("serviceCredit") : tr("terms")}`}
              dimmed={tab !== "AVAILABLE"}
            >
              {c.expiringSoon && <span className="rounded border border-warning-700 px-2 py-1 text-xs text-warning-700">{tr("expiringSoon")}</span>}
            </CouponCard>
          ))}
        </ul>
      )}
    </div>
  );
}
