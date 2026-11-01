package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.trade.api.ActionPermission;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.pricing.PricingService;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePricingInput;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 组装 CartResult：按店铺分组、失效行、降价提示、已勾选合计（CART 模式计价，不算运费与税）、各行与店铺当前可执行的操作。
 * 店铺名由 web-buyer 经商家模块补充（交易不调用商家模块，调用矩阵）。
 */
@Component
public class CartViews {

    private final CartCatalog catalog;
    private final PricingService pricing;

    CartViews(CartCatalog catalog, PricingService pricing) {
        this.catalog = catalog;
        this.pricing = pricing;
    }

    public CartApi.CartResult build(
            Long userId, CartModel m, long requestSeq, List<CartApi.CartAdjustment> adjustments) {
        CartCatalog.Facts facts =
                catalog.load(m.lines.stream().map(l -> l.offerId).toList());
        Map<String, PurchaseLimitService.LineVerdict> limits = catalog.limits(userId, m.lines, facts);
        Map<Long, List<CartApi.CartLineView>> bySeller = new LinkedHashMap<>();
        List<CartApi.CartLineView> invalid = new ArrayList<>();
        List<ActionPermission> actions = new ArrayList<>();
        List<PriceLine> selected = new ArrayList<>();
        Money saved = Money.zero();
        for (CartModel.Line l : m.lines) {
            OfferSnapshotView o = facts.offers().get(l.offerId);
            PriceQueryApi.EffectivePriceView p = facts.prices().get(l.offerId);
            String reason = facts.invalidReason(l.offerId);
            Quantity max = maxPurchasable(facts.stockCap(l.offerId), limits.get(l.lineKey));
            if (reason == null && max != null && max.isZero()) {
                reason = PriceWarnings.LIMIT_EXCEEDED;
            }
            Money current = p == null ? null : p.unitPrice();
            CartApi.CartLineView view = new CartApi.CartLineView(
                    l.lineKey,
                    l.cartItemId,
                    l.offerId,
                    l.productId,
                    l.sellerId,
                    o == null ? null : o.sellerSku(),
                    o == null || o.condition() == null ? "NEW" : o.condition().name(),
                    o == null ? null : title(o),
                    o == null ? null : o.image(),
                    o == null ? List.of() : saleAttrs(o),
                    l.quantity,
                    current,
                    l.addPrice,
                    current != null && current.lessThan(l.addPrice),
                    l.selected && reason == null,
                    reason,
                    max,
                    l.extAttrs,
                    List.of(),
                    List.of());
            if (reason != null) {
                invalid.add(view);
                actions.add(new ActionPermission("REMOVE", l.lineKey, true, null, Map.of()));
                continue;
            }
            bySeller.computeIfAbsent(l.sellerId, k -> new ArrayList<>()).add(view);
            Map<String, Object> qtyConstraints = new LinkedHashMap<>();
            qtyConstraints.put("min", 1);
            if (max != null) {
                qtyConstraints.put("maxQuantity", max.value().intValue());
            }
            actions.add(new ActionPermission("CHANGE_QTY", l.lineKey, true, null, qtyConstraints));
            actions.add(new ActionPermission("CHANGE_SKU", l.lineKey, true, null, Map.of()));
            actions.add(new ActionPermission(l.selected ? "UNSELECT" : "SELECT", l.lineKey, true, null, Map.of()));
            actions.add(new ActionPermission("REMOVE", l.lineKey, true, null, Map.of()));
            if (l.selected) {
                selected.add(PricingService.line(l.lineKey, l.offerId, l.planId == 0 ? null : l.planId, l.quantity));
                if (p.regularPrice() != null && p.regularPrice().greaterThan(p.unitPrice())) {
                    saved = saved.plus(p.regularPrice().minus(p.unitPrice()).times(l.quantity.value()));
                }
            }
        }
        List<CartApi.CartShopGroup> groups = new ArrayList<>();
        for (Map.Entry<Long, List<CartApi.CartLineView>> e : bySeller.entrySet()) {
            groups.add(new CartApi.CartShopGroup(e.getKey(), null, e.getValue(), List.of()));
            boolean all = e.getValue().stream().allMatch(CartApi.CartLineView::selected);
            actions.add(new ActionPermission(
                    "SELECT_SHOP", String.valueOf(e.getKey()), true, null, Map.of("selected", !all)));
        }
        if (!invalid.isEmpty()) {
            actions.add(new ActionPermission("CLEAR_INVALID", "cart", true, null, Map.of()));
        }
        if (!bySeller.isEmpty()) {
            boolean all = bySeller.values().stream().flatMap(List::stream).allMatch(CartApi.CartLineView::selected);
            actions.add(new ActionPermission("SELECT_ALL", "cart", true, null, Map.of("selected", !all)));
        }
        CartApi.CartSummary summary = summary(userId, selected, saved);
        Map<Long, Map<String, String>> sellerAttrs = new LinkedHashMap<>();
        m.sellerAttrs.forEach((k, v) -> sellerAttrs.put(Long.parseLong(k), v));
        return new CartApi.CartResult(
                m.version,
                requestSeq,
                groups,
                invalid,
                summary,
                adjustments == null ? List.of() : adjustments,
                m.cartAttrs,
                sellerAttrs,
                actions);
    }

    private CartApi.CartSummary summary(Long userId, List<PriceLine> selected, Money saved) {
        Money zero = Money.zero();
        if (selected.isEmpty()) {
            return new CartApi.CartSummary(0, zero, zero, zero, zero, zero);
        }
        PriceResult r = pricing.price(PricingMode.CART, userId, selected, TradePricingInput.empty())
                .result();
        Map<com.yuanyuan.pricing.core.AmountComponent, Money> byComp = new HashMap<>();
        for (com.yuanyuan.pricing.core.AmountDetail d : r.details()) {
            byComp.merge(d.component(), d.amount(), Money::plus);
        }
        Money orderPromo = byComp.getOrDefault(com.yuanyuan.pricing.core.AmountComponent.ORDER_PROMO, zero)
                .negate();
        Money coupon = byComp.getOrDefault(com.yuanyuan.pricing.core.AmountComponent.COUPON, zero)
                .negate();
        Money subtotal = r.totals().item().minus(r.totals().discount());
        return new CartApi.CartSummary(
                selected.size(),
                r.totals().item(),
                orderPromo,
                coupon,
                subtotal,
                saved.plus(r.totals().discount()));
    }

    static Quantity maxPurchasable(Quantity stockCap, PurchaseLimitService.LineVerdict limit) {
        Quantity lim = limit == null ? null : limit.maxPurchasable();
        if (stockCap == null) {
            return lim;
        }
        return lim == null || stockCap.compareTo(lim) < 0 ? stockCap : lim;
    }

    static String title(OfferSnapshotView o) {
        return o.titleSuffix() == null || o.titleSuffix().isBlank() ? o.title() : o.title() + " " + o.titleSuffix();
    }

    /** 规格值（快照只有维度取值，没有维度名，name 为空串，前端只展示取值；变更 #84）。 */
    static List<SaleAttr> saleAttrs(OfferSnapshotView o) {
        List<SaleAttr> out = new ArrayList<>();
        if (o.variantAttrs() != null) {
            for (VariantAttr a : o.variantAttrs()) {
                out.add(new SaleAttr("", a.value()));
            }
        }
        return out;
    }

    static String reasonText(String code) {
        return switch (code) {
            case PriceWarnings.OUT_OF_STOCK -> "Out of stock";
            case PriceWarnings.GIFT_ONLY -> "Gift only";
            case PriceWarnings.SALE_MODE_UNSUPPORTED -> "Pre-order not supported";
            case PriceWarnings.LIMIT_EXCEEDED -> "Purchase limit reached";
            default -> "No longer available";
        };
    }
}
