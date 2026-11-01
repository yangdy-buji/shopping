import { formatSaleEnds, money, strikeLabel, type ProductOffer } from "@/lib/product";

/**
 * 价格展示（价格模型“划线价规则”、买家端全局规范）：美元、不含税；划线价只在价格模块判定有效时出现，标注依据（Was / MSRP）；
 * 限时价标注截止时间（洛杉矶时区）；隐藏价格的 offer 不展示金额。前端只展示，不做金额运算（不显示自算的折扣）。
 */
export function PriceBlock({ offer }: { offer: ProductOffer | undefined }) {
  if (!offer) return null;
  if (offer.priceHidden) {
    return <p className="text-lg font-medium">See price in cart</p>;
  }
  const p = offer.price;
  if (!p?.unitPrice) {
    return <p className="text-ink-muted">Price not available</p>;
  }
  const label = strikeLabel(p.strikeType);
  const sale = p.source === "SALE";
  return (
    <div className="space-y-1" data-testid="price-block">
      {sale && (
        <p className="inline-block rounded bg-danger-600 px-2 py-0.5 text-xs font-semibold text-white">Limited-time deal</p>
      )}
      <p className="flex flex-wrap items-baseline gap-x-3">
        <span className="text-3xl font-semibold" data-testid="unit-price">
          <span className="sr-only">Price: </span>
          {money(p.unitPrice)}
        </span>
        {label && p.strikePrice && (
          <span className="text-sm text-ink-muted" data-testid="strike-price">
            {label}: <s>{money(p.strikePrice)}</s>
          </span>
        )}
      </p>
      {sale && p.saleEndsAt && (
        <p className="text-sm text-ink-muted" data-testid="sale-ends">
          Deal ends {formatSaleEnds(p.saleEndsAt)}
        </p>
      )}
      <p className="text-xs text-ink-muted">Price shown before tax.</p>
    </div>
  );
}
