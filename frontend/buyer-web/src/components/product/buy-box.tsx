import { StockAlertButton } from "@/components/assets/product-asset-buttons";
import { Button } from "@/components/ui/button";
import { PurchaseWithServices } from "./add-to-cart";
import { DeliveryEstimateBox } from "./buy-box-estimates";
import type { ProductOffer, ProductPage } from "@/lib/product";

/**
 * 购买区：库存状态、配送与退货、保修、加入购物车与立即购买（迭代 2）。停产、缺货、不可购买时按钮禁用并说明原因。
 * 配送方标识：一期只有自营（平台配送）。
 */
export function BuyBox({ page, offer }: { page: ProductPage; offer: ProductOffer | undefined }) {
  const discontinued = page.availability === "DISCONTINUED";
  const inStock = page.availability === "IN_STOCK";
  return (
    <div className="space-y-4 rounded-lg border border-line p-4">
      <p
        className={inStock ? "font-semibold text-success-700" : "font-semibold text-danger-600"}
        data-testid="availability"
      >
        {discontinued ? "Discontinued" : inStock ? "In stock" : "Currently unavailable"}
      </p>
      {discontinued && <p className="text-sm">This item has been discontinued and is no longer sold.</p>}
      {!discontinued && !inStock && (
        <p className="text-sm">We don&apos;t know when or if this item will be back in stock.</p>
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
            {inStock ? "Currently unavailable" : discontinued ? "No longer available" : "Out of stock"}
          </Button>
          <p id="cart-note" className="text-xs text-ink-muted">
            This item can&apos;t be added to your cart right now.
          </p>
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
              <dt className="text-ink-muted">Sold by</dt>
              <dd>{offer.shopName}</dd>
            </div>
          )}
          {offer.fulfillmentType === "PHYSICAL" && (
            <div className="flex gap-2">
              <dt className="text-ink-muted">Ships from</dt>
              <dd>Yuanyuan warehouse</dd>
            </div>
          )}
          {offer.fulfillmentType !== "PHYSICAL" && <VirtualTerms offer={offer} />}
          {offer.returnPolicy && offer.fulfillmentType === "PHYSICAL" && (
            <div className="flex gap-2">
              <dt className="text-ink-muted">Returns</dt>
              <dd>
                {offer.returnPolicy.returnable
                  ? `${offer.returnPolicy.returnDays}-day returns${offer.returnPolicy.buyerPaysReturnShipping ? " (buyer pays return shipping)" : ", free return shipping"}`
                  : "Not returnable"}
              </dd>
            </div>
          )}
          {offer.warranty && (
            <div className="flex gap-2">
              <dt className="text-ink-muted">Warranty</dt>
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
  const t = (offer.virtualTerms ?? {}) as Record<string, unknown>;
  if (offer.fulfillmentType === "VOUCHER") {
    const validity = t.validTo
      ? `Valid until ${String(t.validTo)}`
      : t.validDays
        ? `Valid for ${String(t.validDays)} days after purchase`
        : undefined;
    return (
      <>
        <div className="flex gap-2">
          <dt className="text-ink-muted">Voucher</dt>
          <dd>
            {t.totalUses ? `${String(t.totalUses)} use${Number(t.totalUses) === 1 ? "" : "s"}` : "Service voucher"}
            {validity ? ` · ${validity}` : ""}
            {t.allStores ? " · All our stores" : t.storeCount ? ` · ${String(t.storeCount)} store(s)` : ""}
          </dd>
        </div>
        <div className="flex gap-2">
          <dt className="text-ink-muted">Refunds</dt>
          <dd className={t.refundPolicy === "NON_REFUNDABLE" ? "font-semibold text-danger" : undefined}>
            {t.refundPolicy === "NON_REFUNDABLE"
              ? "Non-refundable"
              : t.refundPolicy === "ANYTIME"
                ? "Unused uses refundable until it expires"
                : "Unused uses refundable any time; refunded automatically when it expires"}
          </dd>
        </div>
      </>
    );
  }
  return (
    <>
      <div className="flex gap-2">
        <dt className="text-ink-muted">Delivery</dt>
        <dd>Digital code, available in your account right after payment</dd>
      </div>
      <div className="flex gap-2">
        <dt className="text-ink-muted">Refunds</dt>
        <dd className="font-semibold">Refundable until you view the code. After that, only if the code doesn&apos;t work.</dd>
      </div>
    </>
  );
}
