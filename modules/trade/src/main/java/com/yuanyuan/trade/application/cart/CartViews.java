package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.trade.api.ActionPermission;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.pricing.PricingService;
import com.yuanyuan.trade.application.pricing.PromoNudges;
import com.yuanyuan.trade.domain.LineAttrs;
import com.yuanyuan.trade.domain.OfferDisplay;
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
 *
 * <p>失效行（下架、无价、缺货、限购已满）单独列出、不参与勾选与合计，只能删除或一键清理（CLEAR_INVALID）。
 * 合计只算已勾选的有效行，走与结算同一条计价流水线的 CART 模式（只到优惠券，无运费、税与选仓），前端不再单独算价。
 * 店铺分组的凑单提示取同一次 CART 计价中营销给出的 nudges（满减差额；CART 模式不算运费优惠，无包邮差额，iteration-4 #331）。
 */
@Component
public class CartViews {

    private final CartCatalog catalog;
    private final PricingService pricing;
    private final ExtDefinitionQueryApi extDefinitions;

    CartViews(CartCatalog catalog, PricingService pricing, ExtDefinitionQueryApi extDefinitions) {
        this.catalog = catalog;
        this.pricing = pricing;
        this.extDefinitions = extDefinitions;
    }

    /** 购物车行视图：当前有效价低于加购价时标记降价；失效原因不为空的行不可勾选。 */
    private static CartApi.CartLineView lineView(
            CartModel.Line l,
            OfferSnapshotView o,
            Money current,
            String reason,
            Quantity max,
            Map<Long, Money> servicePrices,
            Map<String, ExtDefinitionView> defs) {
        return new CartApi.CartLineView(
                l.lineKey,
                l.cartItemId,
                l.offerId,
                l.productId,
                l.sellerId,
                o == null ? null : o.sellerSku(),
                o == null || o.condition() == null ? "NEW" : o.condition().name(),
                o == null ? null : OfferDisplay.title(o),
                o == null ? null : o.image(),
                o == null ? List.of() : OfferDisplay.saleAttrs(o),
                l.quantity,
                current,
                l.addPrice,
                current != null && current.lessThan(l.addPrice),
                l.selected && reason == null,
                reason,
                max,
                l.extAttrs,
                o == null || o.services() == null
                        ? List.of()
                        : o.services().stream()
                                .map(s -> new CartApi.ServiceLineView(
                                        s.serviceOfferId(),
                                        s.title(),
                                        s.mode(),
                                        "INCLUDED".equals(s.mode())
                                                ? Money.zero(SiteContext.currency())
                                                : servicePrices.get(s.serviceOfferId()),
                                        "INCLUDED".equals(s.mode()) || l.serviceOfferIds.contains(s.serviceOfferId()),
                                        s.kind().deliveredByProvider()))
                                .toList(),
                List.of(),
                o == null ? List.of() : o.extAttrOptions(),
                o == null ? List.of() : LineAttrs.check(defs, o, l.extAttrs).unresolved(),
                o == null || o.familyId() <= 0 ? null : o.familyId());
    }

    /** 有效行的操作：改数量（1 ~ 可购上限）、换规格、勾选 / 取消勾选、删除；有可选属性或有待处理属性时可改属性。 */
    private static void lineActions(
            CartModel.Line l, Quantity max, CartApi.CartLineView view, List<ActionPermission> actions) {
        Map<String, Object> qtyConstraints = new LinkedHashMap<>();
        qtyConstraints.put("min", 1);
        if (max != null) {
            qtyConstraints.put("maxQuantity", max.value().intValue());
        }
        actions.add(new ActionPermission("CHANGE_QTY", l.lineKey, true, null, qtyConstraints));
        actions.add(new ActionPermission("CHANGE_SKU", l.lineKey, true, null, Map.of()));
        actions.add(new ActionPermission(l.selected ? "UNSELECT" : "SELECT", l.lineKey, true, null, Map.of()));
        actions.add(new ActionPermission("REMOVE", l.lineKey, true, null, Map.of()));
        if (!view.attrOptions().isEmpty() || !view.unresolvedAttrs().isEmpty()) {
            actions.add(new ActionPermission("CHANGE_LINE_ATTRS", l.lineKey, true, null, Map.of()));
        }
    }

    public CartApi.CartResult build(
            Long userId, CartModel m, long requestSeq, List<CartApi.CartAdjustment> adjustments) {
        CartCatalog.Facts facts =
                catalog.load(m.lines.stream().map(l -> l.offerId).toList(), userId);
        Map<String, PurchaseLimitService.LineVerdict> limits = catalog.limits(userId, m.lines, facts);
        Map<Long, List<CartApi.CartLineView>> bySeller = new LinkedHashMap<>();
        List<CartApi.CartLineView> invalid = new ArrayList<>();
        List<ActionPermission> actions = new ArrayList<>();
        List<PriceLine> selected = new ArrayList<>();
        Map<String, List<Long>> servicesByLine = new LinkedHashMap<>();
        Map<Long, Money> servicePrices = catalog.servicePrices(facts);
        Map<String, ExtDefinitionView> defs = extDefinitions.all();
        Money saved = Money.zero(SiteContext.currency());
        for (CartModel.Line l : m.lines) {
            // 注意：这里的 max 未扣除同 offer 其他行已占的限购额度（CartService.cap 会扣），展示上限可能略宽，提交时以完整校验为准
            OfferSnapshotView o = facts.offers().get(l.offerId);
            PriceQueryApi.EffectivePriceView p = facts.prices().get(l.offerId);
            String reason = facts.invalidReason(l.offerId);
            Quantity max = maxPurchasable(facts.stockCap(l.offerId), limits.get(l.lineKey));
            // 可买上限为 0（限购已用完）：保留行与数量，但按失效展示
            if (reason == null && max != null && max.isZero()) {
                reason = PriceWarnings.LIMIT_EXCEEDED;
            }
            Money current = p == null ? null : p.unitPrice();
            CartApi.CartLineView view = lineView(l, o, current, reason, max, servicePrices, defs);
            if (reason != null) {
                invalid.add(view);
                actions.add(new ActionPermission("REMOVE", l.lineKey, true, null, Map.of()));
                continue;
            }
            bySeller.computeIfAbsent(l.sellerId, k -> new ArrayList<>()).add(view);
            lineActions(l, max, view, actions);
            if (l.selected) {
                selected.add(PricingService.line(l.lineKey, l.offerId, l.planId == 0 ? null : l.planId, l.quantity));
                servicesByLine.put(l.lineKey, l.serviceOfferIds);
                // 限时价相对标准价的差额计入“已省”（限时价是基础价，不产生优惠明细）
                if (p.regularPrice() != null && p.regularPrice().greaterThan(p.unitPrice())) {
                    saved = saved.plus(p.regularPrice().minus(p.unitPrice()).times(l.quantity.value()));
                }
            }
        }
        // 已勾选行按 CART 模式计价一次：合计与凑单提示（营销 nudges，按卖家）同源
        PricingService.Priced priced = selected.isEmpty()
                ? null
                : pricing.price(PricingMode.CART, userId, selected, TradePricingInput.cart(servicesByLine));
        Map<Long, List<CartApi.PromoHint>> hintsBySeller = PromoNudges.bySeller(priced);
        List<CartApi.CartShopGroup> groups = new ArrayList<>();
        for (Map.Entry<Long, List<CartApi.CartLineView>> e : bySeller.entrySet()) {
            List<CartApi.PromoHint> hints = hintsBySeller.getOrDefault(e.getKey(), List.of());
            groups.add(new CartApi.CartShopGroup(
                    e.getKey(),
                    null,
                    e.getValue(),
                    hints.stream().map(CartApi.PromoHint::message).toList(),
                    hints));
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
        CartApi.CartSummary summary = summary(priced, selected, saved);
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

    /** 已勾选行的合计：CART 模式计价得出商品金额、满减、预估券（营销按买家已领券预估）、预估小计与已省。 */
    private static CartApi.CartSummary summary(PricingService.Priced priced, List<PriceLine> selected, Money saved) {
        Money zero = Money.zero(SiteContext.currency());
        if (selected.isEmpty() || priced == null) {
            return new CartApi.CartSummary(0, zero, zero, zero, zero, zero);
        }
        PriceResult r = priced.result();
        Map<com.yuanyuan.pricing.core.AmountComponent, Money> byComp = new HashMap<>();
        for (com.yuanyuan.pricing.core.AmountDetail d : r.details()) {
            byComp.merge(d.component(), d.amount(), Money::plus);
        }
        Money orderPromo = byComp.getOrDefault(com.yuanyuan.pricing.core.AmountComponent.ORDER_PROMO, zero)
                .negate();
        Money coupon = byComp.getOrDefault(com.yuanyuan.pricing.core.AmountComponent.COUPON, zero)
                .negate();
        Money subtotal = r.totals().item().minus(r.totals().discount());
        Quantity units = Quantity.ZERO;
        for (PriceLine l : selected) {
            units = units.plus(l.quantity());
        }
        return new CartApi.CartSummary(
                // 已勾选件数（数量合计），与页头角标同一口径（验收 2026-12-17）
                units.value().setScale(0, java.math.RoundingMode.CEILING).intValueExact(),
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
