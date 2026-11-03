import { Button } from "@/components/ui/button";
import { AddToCart } from "./add-to-cart";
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
        <AddToCart offerId={offer.offerId} returnTo={page.url ?? "/"} price={offer.price?.unitPrice} />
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
          {offer.returnPolicy && (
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
