"use client";

import Link from "next/link";
import { formatMoney, type BuyerComponents } from "@yuanyuan/api-client";
import { useLocale, useTranslations } from "next-intl";
import { useSiteParams } from "@/components/site/site-params";
import { formatDate } from "@/lib/format";
import { DEFAULT_LOCALE } from "@/i18n/config";

export type PromotionDetail =
  BuyerComponents["schemas"]["PromotionDetailResponse"];
type CouponMoney = BuyerComponents["schemas"]["CouponMoney"];

/** 活动金额；缺币种时用站点币种。 */
function money(m: CouponMoney | undefined, fallbackCurrency: string): string {
  return m?.amount
    ? formatMoney({
        amount: m.amount,
        currency: m.currency || fallbackCurrency,
      }, DEFAULT_LOCALE)
    : "";
}

/** 活动详情（中国站 §5.11 G10，C4-2c，cn-#45；两站共用）：规则、满减阶梯、包邮门槛、买赠、有效期与适用商品入口。 */
export function PromotionDetailView({
  promotion,
}: {
  promotion: PromotionDetail;
}) {
  const t = useTranslations("promotion.promotionDetail");
  const locale = useLocale();
  const site = useSiteParams();
  const day = (iso?: string) =>
    formatDate(iso, locale, {
      year: "numeric",
      month: "short",
      day: "numeric",
      timeZone: site.businessZone,
    });
  const tiers = promotion.tiers ?? [];
  const gift = promotion.gift;
  const free = promotion.freeShipping;
  const scope = promotion.scope;
  const path = promotion.qualifyingItemsPath;
  return (
    <article className="space-y-6" data-testid="promotion-detail">
      <header className="space-y-1">
        <h1 className="text-2xl font-semibold">{promotion.label}</h1>
        <p className="text-sm text-ink-muted" data-testid="promotion-period">
          {promotion.endAt
            ? t("period", {
                start: day(promotion.startAt),
                end: day(promotion.endAt),
              })
            : t("noEnd", { start: day(promotion.startAt) })}
        </p>
      </header>
      <section aria-labelledby="promo-rules" className="space-y-3">
        <h2 id="promo-rules" className="text-lg font-semibold">
          {t("rules")}
        </h2>
        {tiers.length > 0 && (
          <ul
            className="list-disc space-y-1 ps-5"
            data-testid="promotion-tiers"
          >
            {tiers.map((tier) => (
              <li key={`${tier.threshold?.amount}-${tier.discount?.amount}`}>
                {t("tier", {
                  threshold: money(tier.threshold, site.currency),
                  discount: money(tier.discount, site.currency),
                })}
              </li>
            ))}
          </ul>
        )}
        {free && (
          <p data-testid="promotion-free-shipping">
            {free.threshold?.amount && Number(free.threshold.amount) > 0
              ? t("freeShippingOver", {
                  threshold: money(free.threshold, site.currency),
                })
              : t("freeShipping")}
          </p>
        )}
        {gift && (
          <div className="space-y-1" data-testid="promotion-gift">
            <p>
              {gift.trigger === "QUANTITY"
                ? t("giftByQuantity", {
                    count: gift.threshold ?? "",
                    choose: gift.chooseCount ?? 1,
                  })
                : t("giftByAmount", {
                    threshold: money({ amount: gift.threshold }, site.currency),
                    choose: gift.chooseCount ?? 1,
                  })}
            </p>
            {gift.repeatable && (gift.perOrderMax ?? 0) > 1 && (
              <p className="text-sm text-ink-muted">
                {t("giftRepeatable", { max: gift.perOrderMax ?? 1 })}
              </p>
            )}
            {gift.perBuyerLimit ? (
              <p className="text-sm text-ink-muted">
                {t("giftPerBuyer", { limit: gift.perBuyerLimit })}
              </p>
            ) : null}
            {gift.returnPolicyText && (
              <p className="text-sm text-ink-muted">{gift.returnPolicyText}</p>
            )}
          </div>
        )}
        <p className="text-sm text-ink-muted">
          {promotion.includeSalePrice
            ? t("includesSaleItems")
            : t("excludesSaleItems")}
        </p>
      </section>
      <section aria-labelledby="promo-scope" className="space-y-2">
        <h2 id="promo-scope" className="text-lg font-semibold">
          {t("eligibleItems")}
        </h2>
        <p data-testid="promotion-scope">
          {scope?.allItems ? t("allItems") : t("selectedItems")}
        </p>
        {(scope?.excludeProductIds?.length ?? 0) > 0 && (
          <p className="text-sm text-ink-muted">{t("someExcluded")}</p>
        )}
        {path && path.startsWith("/") && !path.startsWith("//") && (
          <Link
            href={path}
            className="inline-block font-semibold text-brand-600 hover:underline"
          >
            {t("shopQualifyingItems")}
          </Link>
        )}
      </section>
    </article>
  );
}
