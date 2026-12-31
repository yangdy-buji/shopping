import { StockAlertButton } from "@/components/assets/product-asset-buttons";
import { SelfOperatedTag } from "./self-operated-tag";
import { Button } from "@/components/ui/button";
import { PurchaseWithServices } from "./add-to-cart";
import { DeliveryEstimateBox } from "./buy-box-estimates";
import { TRUST_ICONS, TrustIcon } from "@/components/site/trust-icon";
import type { ProductOffer, ProductPage } from "@/lib/product";
import { freeShippingText, type StoreFreeShipping } from "@/lib/site";
import type { MoneyData } from "@/lib/trade";
import { useTranslations } from "next-intl";

/**
 * 购买区：库存状态、配送与退货、保修、加入购物车与立即购买（迭代 2）。停产、缺货、不可购买时按钮禁用并说明原因。
 * 发货地只在自营商品上写：第三方商家从自己的仓库发货（iteration-5 #1069）。
 */
export function BuyBox({
  page,
  offer,
  freeShipping = null,
  showShipsFrom = true,
}: {
  page: ProductPage;
  offer: ProductOffer | undefined;
  /** 全店满额包邮（变更 iteration-5 #625）；没有生效活动时为 null，不显示包邮项。 */
  freeShipping?: StoreFreeShipping | null;
  /** 是否显示“发货地”：中国站不显示（cn-#109）。 */
  showShipsFrom?: boolean;
}) {
  const tr = useTranslations("product.buyBox");
  const ts = useTranslations("lib.site");
  const discontinued = page.availability === "DISCONTINUED";
  const inStock = page.availability === "IN_STOCK";
  const freeShippingLine = freeShipping ? freeShippingText(freeShipping, ts) : null;
  return (
    <div className="space-y-5">
      <p
        className={inStock ? "font-semibold text-success-700" : "font-semibold text-danger-600"}
        data-testid="availability"
      >
        {discontinued ? tr("discontinued") : inStock ? tr("inStock") : tr("currentlyUnavailable")}
      </p>
      {discontinued && <p className="text-sm">{tr("thisItemHasBeenDiscontinued")}</p>}
      {!discontinued && !inStock && (
        <p className="text-sm">{tr("weDontKnowWhenOr")}</p>
      )}
      {inStock && offer?.offerId && offer.purchasable !== false ? (
        <PurchaseWithServices
          offerId={offer.offerId}
          returnTo={page.url ?? "/"}
          price={offer.priceHidden ? undefined : offer.price?.unitPrice}
          attrChoices={offer.attrChoices}
        />
      ) : (
        <div className="space-y-1">
          <Button className="w-full" disabled aria-describedby="cart-note">
            {inStock ? tr("currentlyUnavailable") : discontinued ? tr("noLongerAvailable") : tr("outOfStock")}
          </Button>
          <p id="cart-note" className="text-xs text-ink-muted">{tr("thisItemCantBeAdded")}</p>
        </div>
      )}
      {/* 与后端 requireWatchable 同一口径：看库存，不看 availability（有库存但没有有效价格时也是“不可购买”，却不会有到货事件） */}
      {!discontinued && offer?.inStock === false && page.productId && offer.offerId && offer.fulfillmentType === "PHYSICAL" && (
        <StockAlertButton productId={page.productId} offerId={offer.offerId} returnTo={page.url ?? "/"} />
      )}
      {inStock && offer?.offerId && offer.fulfillmentType === "PHYSICAL" && !offer.pickupOnly && (
        <DeliveryEstimateBox
          offerId={offer.offerId}
          price={offer.priceHidden ? undefined : (offer.price?.unitPrice as MoneyData | undefined)}
          freeShipping={freeShipping}
        />
      )}
      {offer && (
        // 购买区保障信息（VS Mall 改版 #629：送达、退货、支付安全、发货方），每项的值都来自商品 / 促销数据
        <dl className="space-y-3.5 rounded-[var(--radius-card)] bg-surface-muted px-5 py-[18px] text-sm leading-normal" data-testid="assurances">
          {offer.pickupOnly && (
            <Assurance icon={TRUST_ICONS.truck} term={tr("pickupTerm")}>
              {tr("pickupOnly")}
            </Assurance>
          )}
          {offer.fulfillmentType === "PHYSICAL" && !offer.pickupOnly && freeShipping && (
            <Assurance icon={TRUST_ICONS.truck} term={tr("shipping")}>
              {freeShippingLine}
            </Assurance>
          )}
          {offer.returnPolicy && offer.fulfillmentType === "PHYSICAL" && (
            <Assurance icon={TRUST_ICONS.returns} term={tr("returns")}>
              {offer.returnPolicy.returnable
                ? `${tr("returnDays", { days: String(offer.returnPolicy.returnDays ?? "") })}${offer.returnPolicy.buyerPaysReturnShipping ? tr("buyerPaysReturnShipping") : tr("freeReturnShipping")}`
                : offer.returnPolicy.qualityHours
                  ? tr("freshReturn", { hours: String(offer.returnPolicy.qualityHours) })
                  : offer.returnPolicy.exemptReason
                    ? tr("exemptReturn", { reason: tr(`exemptReasons.${offer.returnPolicy.exemptReason}`) })
                    : tr("notReturnable")}
            </Assurance>
          )}
          {offer.fulfillmentType !== "PHYSICAL" && <VirtualTerms offer={offer} />}
          <Assurance icon={TRUST_ICONS.lock} term={tr("secureCheckout")}>
            {tr("secureCheckoutText")}
          </Assurance>
          {offer.shopName && (
            <Assurance icon={TRUST_ICONS.shield} term={tr("soldBy")}>
              {offer.shopName} <SelfOperatedTag show={offer.selfOperated} />
            </Assurance>
          )}
          {showShipsFrom && !offer.seller && offer.fulfillmentType === "PHYSICAL" && (
            <Assurance icon={TRUST_ICONS.box} term={tr("shipsFrom")}>{tr("ourWarehouse")}</Assurance>
          )}
          {offer.warranty && (
            <Assurance icon={TRUST_ICONS.badge} term={tr("warranty")}>{offer.warranty.name}</Assurance>
          )}
        </dl>
      )}
    </div>
  );
}

/** 一项保障：图标与名称在 dt，说明在 dd（dl 里的 div 只能包 dt / dd，图标放进 dt）。没有图标的项与上一项对齐。 */
function Assurance({ icon, term, children }: { icon?: string; term: string; children: React.ReactNode }) {
  return (
    <div className="relative min-h-9 pl-12">
      <dt className="text-[15px] font-semibold text-ink">
        {icon && (
          <span className="absolute left-0 top-0 flex h-9 w-9 items-center justify-center rounded-full bg-brand-50 text-brand-600">
            <TrustIcon d={icon} size={18} />
          </span>
        )}
        {term}
      </dt>
      <dd className="text-ink-muted">{children}</dd>
    </div>
  );
}

/**
 * 服务券 / 数字凭证的购买前条款（迭代 5 切片 5A；专题“虚拟商品与租赁”：不可退、查看后不退须在购买前醒目展示）。
 */
export function VirtualTerms({ offer }: { offer: ProductOffer }) {
  const tr = useTranslations("product.buyBox");
  const t = (offer.virtualTerms ?? {}) as Record<string, unknown>;
  if (offer.fulfillmentType === "VOUCHER") {
    const validity = t.validTo
      ? tr("validUntil", { date: String(t.validTo) })
      : t.validDays
        ? tr("validForDays", { days: String(t.validDays) })
        : undefined;
    return (
      <>
        <div className="relative min-h-9 pl-12">
          <dt className="text-[15px] font-semibold text-ink">{tr("voucher")}</dt>
          <dd className="text-ink-muted">
            {t.totalUses ? tr("uses", { count: Number(t.totalUses) }) : tr("serviceVoucher")}
            {validity ? tr("dotSuffix", { text: validity }) : ""}
            {t.allStores ? tr("allOurStores") : t.storeCount ? tr("storeCount", { count: String(t.storeCount) }) : ""}
          </dd>
        </div>
        <div className="relative min-h-9 pl-12">
          <dt className="text-[15px] font-semibold text-ink">{tr("refunds")}</dt>
          <dd className={t.refundPolicy === "NON_REFUNDABLE" ? "font-semibold text-danger-600" : undefined}>
            {t.refundPolicy === "NON_REFUNDABLE"
              ? tr("nonRefundable")
              : t.refundPolicy === "ANYTIME"
                ? tr("unusedUsesRefundableUntilIt")
                : tr("unusedUsesRefundableAnyTime")}
          </dd>
        </div>
      </>
    );
  }
  return (
    <>
      <div className="relative min-h-9 pl-12">
        <dt className="text-[15px] font-semibold text-ink">{tr("delivery")}</dt>
        <dd className="text-ink-muted">{tr("digitalCodeAvailableInYour")}</dd>
      </div>
      <div className="relative min-h-9 pl-12">
        <dt className="text-[15px] font-semibold text-ink">{tr("refunds")}</dt>
        <dd className="font-semibold text-ink">{tr("refundableUntilYouViewThe")}</dd>
      </div>
    </>
  );
}
