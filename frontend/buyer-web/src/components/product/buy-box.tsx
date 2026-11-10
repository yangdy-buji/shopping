import { StockAlertButton } from "@/components/assets/product-asset-buttons";
import { Button } from "@/components/ui/button";
import { PurchaseWithServices } from "./add-to-cart";
import { DeliveryEstimateBox } from "./buy-box-estimates";
import type { ProductOffer, ProductPage } from "@/lib/product";
import { useTranslations } from "next-intl";

/**
 * 购买区：库存状态、配送与退货、保修、加入购物车与立即购买（迭代 2）。停产、缺货、不可购买时按钮禁用并说明原因。
 * 配送方标识：一期只有自营（平台配送）。
 */
export function BuyBox({ page, offer }: { page: ProductPage; offer: ProductOffer | undefined }) {
  const tr = useTranslations("product.buyBox");
  const discontinued = page.availability === "DISCONTINUED";
  const inStock = page.availability === "IN_STOCK";
  return (
    <div className="space-y-4 rounded-lg border border-line p-4">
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
          price={offer.price?.unitPrice}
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
      {inStock && offer?.offerId && offer.fulfillmentType === "PHYSICAL" && (
        <DeliveryEstimateBox offerId={offer.offerId} />
      )}
      {offer && (
        <dl className="space-y-2 text-sm">
          {offer.shopName && (
            <div className="flex gap-2">
              <dt className="text-ink-muted">{tr("soldBy")}</dt>
              <dd>{offer.shopName}</dd>
            </div>
          )}
          {offer.fulfillmentType === "PHYSICAL" && (
            <div className="flex gap-2">
              <dt className="text-ink-muted">{tr("shipsFrom")}</dt>
              <dd>{tr("yuanyuanWarehouse")}</dd>
            </div>
          )}
          {offer.fulfillmentType !== "PHYSICAL" && <VirtualTerms offer={offer} />}
          {offer.returnPolicy && offer.fulfillmentType === "PHYSICAL" && (
            <div className="flex gap-2">
              <dt className="text-ink-muted">{tr("returns")}</dt>
              <dd>
                {offer.returnPolicy.returnable
                  ? `${offer.returnPolicy.returnDays}-day returns${offer.returnPolicy.buyerPaysReturnShipping ? tr("buyerPaysReturnShipping") : tr("freeReturnShipping")}`
                  : tr("notReturnable")}
              </dd>
            </div>
          )}
          {offer.warranty && (
            <div className="flex gap-2">
              <dt className="text-ink-muted">{tr("warranty")}</dt>
              <dd>{offer.warranty.name}</dd>
            </div>
          )}
        </dl>
      )}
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
        <div className="flex gap-2">
          <dt className="text-ink-muted">{tr("voucher")}</dt>
          <dd>
            {t.totalUses ? tr("uses", { count: Number(t.totalUses) }) : tr("serviceVoucher")}
            {validity ? tr("dotSuffix", { text: validity }) : ""}
            {t.allStores ? tr("allOurStores") : t.storeCount ? tr("storeCount", { count: String(t.storeCount) }) : ""}
          </dd>
        </div>
        <div className="flex gap-2">
          <dt className="text-ink-muted">{tr("refunds")}</dt>
          <dd className={t.refundPolicy === "NON_REFUNDABLE" ? "font-semibold text-danger" : undefined}>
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
      <div className="flex gap-2">
        <dt className="text-ink-muted">{tr("delivery")}</dt>
        <dd>{tr("digitalCodeAvailableInYour")}</dd>
      </div>
      <div className="flex gap-2">
        <dt className="text-ink-muted">{tr("refunds")}</dt>
        <dd className="font-semibold">{tr("refundableUntilYouViewThe")}</dd>
      </div>
    </>
  );
}
