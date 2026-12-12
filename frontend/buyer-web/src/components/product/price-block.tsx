import { formatSaleEnds, money, strikeLabel, type ProductOffer } from "@/lib/product";
import { useTranslations } from "next-intl";

/**
 * 价格展示（价格模型“划线价规则”、买家端全局规范）：美元、不含税；划线价只在价格模块判定有效时出现，标注依据（Was / MSRP）；
 * 限时价标注截止时间（站点业务日时区）；隐藏价格的 offer 不展示金额。前端只展示，不做金额运算（不显示自算的折扣）。
 */
export function PriceBlock({ offer, taxInclusive = false }: { offer: ProductOffer | undefined; taxInclusive?: boolean }) {
  const tpr = useTranslations("lib.product");
  const t = useTranslations("product.priceBlock");
  if (!offer) return null;
  if (offer.priceHidden) {
    return <p className="text-lg font-medium">{t("seePriceInCart")}</p>;
  }
  const p = offer.price;
  if (!p?.unitPrice) {
    return <p className="text-ink-muted">{t("priceNotAvailable")}</p>;
  }
  const label = strikeLabel(p.strikeType, tpr);
  const sale = p.source === "SALE";
  return (
    <div className="space-y-1" data-testid="price-block">
      {sale && (
        <p className="inline-block rounded-full bg-danger-600 px-2.5 py-1 text-xs font-bold text-white">{t("limitedTimeDeal")}</p>
      )}
      <p className="flex flex-wrap items-baseline gap-x-3">
        <span className="text-[34px] font-extrabold leading-tight" data-testid="unit-price">
          <span className="sr-only">{t("price")}</span>
          {money(p.unitPrice)}
        </span>
        {label && p.strikePrice && (
          <span className="text-sm text-ink-muted" data-testid="strike-price">
            {label}: <s>{money(p.strikePrice)}</s>
          </span>
        )}
      </p>
      {sale && p.saleEndsAt && (
        <p className="text-sm text-ink-muted" data-testid="sale-ends">{t("dealEnds", { saleEndsAt: formatSaleEnds(p.saleEndsAt) })}
        </p>
      )}
      {/* 价内含税站点（中国站 cn-#37）价格已含税，C5-2b */}
      <p className="text-xs text-ink-muted">{taxInclusive ? t("priceIncludesTax") : t("priceShownBeforeTax")}</p>
    </div>
  );
}
