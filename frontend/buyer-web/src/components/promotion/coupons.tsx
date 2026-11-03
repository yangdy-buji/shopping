"use client";

import { ApiError } from "@yuanyuan/api-client";
import clsx from "clsx";
import { useEffect, useState } from "react";
import { useChallenge } from "@/components/challenge/challenge";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, PageSkeleton } from "@/components/ui/states";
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
import { GENERIC_ERROR } from "@/lib/copy";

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
    <li className={clsx("flex items-center justify-between gap-4 rounded-lg border border-line p-4", dimmed && "opacity-60")}>
      <div className="space-y-1">
        <p className="text-lg font-semibold text-brand-700">{headline}</p>
        <p className="text-sm">{condition}</p>
        <p className="text-xs text-ink-muted">{meta}</p>
      </div>
      {children}
    </li>
  );
}

const TERMS = "No cash value. Non-transferable. One coupon per order.";

/**
 * 可领券列表：offerId 为空是领券中心，否则是商品页“可领的券”。领取后按钮变为“Claimed”；未登录领取提示登录。
 */
export function ClaimableCoupons({ offerId, compact = false }: { offerId?: string; compact?: boolean }) {
  const [items, setItems] = useState<ClaimableCoupon[] | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);

  useEffect(() => {
    couponApi.claimable(offerId).then(setItems, setError);
  }, [offerId]);

  if (error && !items) return compact ? null : <ErrorState error={error} />;
  if (!items) return compact ? null : <PageSkeleton />;
  if (items.length === 0) {
    return compact ? null : <EmptyState title="No coupons right now" description="Check back soon for new offers." />;
  }

  const claim = async (templateId: string) => {
    setBusy(templateId);
    setMessage(null);
    try {
      await couponApi.claim(templateId);
      setItems((list) => (list ?? []).map((c) => (c.templateId === templateId ? { ...c, claimed: true } : c)));
      setMessage("Coupon added to your account.");
    } catch (e) {
      setMessage(e instanceof ApiError ? couponErrorText(e.code, e.message) : GENERIC_ERROR);
    } finally {
      setBusy(null);
    }
  };

  return (
    <section aria-labelledby={compact ? "pdp-coupons" : undefined} className="space-y-2">
      {compact && (
        <h2 id="pdp-coupons" className="text-sm font-semibold">
          Coupons
        </h2>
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
            headline={couponHeadline(c)}
            condition={couponCondition(c)}
            meta={`${c.validityText ?? ""} · ${TERMS}`}
          >
            <Button
              variant={c.claimed ? "secondary" : "primary"}
              disabled={c.claimed}
              loading={busy === c.templateId}
              onClick={() => claim(c.templateId ?? "")}
              aria-label={c.claimed ? `${c.name} claimed` : `Claim ${c.name}`}
            >
              {c.claimed ? "Claimed" : "Claim"}
            </Button>
          </CouponCard>
        ))}
      </ul>
    </section>
  );
}

/** 商品页活动标签（“Save $5 on $50+”“Free shipping on $35+”）。 */
export function PromotionTags({ offerId }: { offerId: string }) {
  const [tags, setTags] = useState<PromotionTag[]>([]);
  useEffect(() => {
    couponApi.tags([offerId]).then((r) => setTags(r[offerId] ?? []), () => setTags([]));
  }, [offerId]);
  if (tags.length === 0) return null;
  return (
    <ul aria-label="Promotions" className="flex flex-wrap gap-2">
      {tags.map((t) => (
        <li key={t.promotionId} className="rounded border border-brand-600 px-2 py-1 text-xs font-medium text-brand-700">
          {t.text}
        </li>
      ))}
    </ul>
  );
}

const TABS: { key: CouponTab; label: string }[] = [
  { key: "AVAILABLE", label: "Available" },
  { key: "USED", label: "Used" },
  { key: "EXPIRED", label: "Expired" },
];

function statusLine(c: BuyerCoupon): string {
  if (c.status === "USED") return `Used on order ${c.usedOrderNo ?? ""}`.trim();
  if (c.status === "LOCKED") return "Applied to an order awaiting payment";
  return expiryText(c.validTo);
}

/** 我的优惠券：可用 / 已使用 / 已过期三个页签，主动兑换优惠码，即将过期（3 天内）标注。 */
export function MyCoupons() {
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
      setMessage(`${c.name} added to your coupons.`);
      setCode("");
      show("AVAILABLE");
    } catch (e) {
      if (challenge.handle(e)) {
        setMessage("Please complete the security check, then redeem again.");
        return;
      }
      setMessage(e instanceof ApiError ? couponErrorText(e.code, e.message) : GENERIC_ERROR);
    } finally {
      setRedeeming(false);
    }
  };

  return (
    <div className="space-y-6">
      <h1 className="text-2xl font-semibold">Your coupons</h1>
      <form
        className="flex gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          if (code.trim()) redeem();
        }}
      >
        <input
          aria-label="Promo code"
          placeholder="Enter a promo code"
          className="flex-1 rounded border border-line px-2 py-1"
          value={code}
          onChange={(e) => setCode(e.target.value)}
        />
        <Button
          type="submit"
          variant="secondary"
          disabled={code.trim() === "" || (challenge.required && !challenge.token)}
          loading={redeeming}
        >
          Redeem
        </Button>
      </form>
      {challenge.widget}
      {message && (
        <p role="status" className="text-sm">
          {message}
        </p>
      )}
      <div role="tablist" aria-label="Coupon status" className="flex gap-4 border-b border-line">
        {TABS.map((t) => (
          <button
            key={t.key}
            role="tab"
            aria-selected={tab === t.key}
            className={clsx("pb-2 text-sm", tab === t.key ? "border-b-2 border-brand-600 font-semibold" : "text-ink-muted")}
            onClick={() => show(t.key)}
          >
            {t.label}
          </button>
        ))}
      </div>
      {error && !page ? (
        <ErrorState error={error} onRetry={() => show(tab)} />
      ) : !page ? (
        <PageSkeleton />
      ) : (page.items ?? []).length === 0 ? (
        <EmptyState title="No coupons here" description={tab === "AVAILABLE" ? "Claim coupons from the coupon center." : ""} />
      ) : (
        <ul className="space-y-2">
          {(page.items ?? []).map((c) => (
            <CouponCard
              key={c.couponId}
              headline={couponHeadline(c)}
              condition={`${couponCondition(c)} · ${c.scopeText ?? ""}`}
              meta={`${statusLine(c)} · ${c.purpose === "COMPENSATION" ? "Service credit" : TERMS}`}
              dimmed={tab !== "AVAILABLE"}
            >
              {c.expiringSoon && <span className="rounded border border-warning-700 px-2 py-1 text-xs text-warning-700">Expiring soon</span>}
            </CouponCard>
          ))}
        </ul>
      )}
    </div>
  );
}
