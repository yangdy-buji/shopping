package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferServiceView;
import com.yuanyuan.trade.api.CartAction;
import com.yuanyuan.trade.api.CartApi.CartAdjustment;
import com.yuanyuan.trade.api.CartApi.CartOwner;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.FieldWhitelist;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.domain.ServiceSelection;
import com.yuanyuan.trade.domain.TradeKeys;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 购物车操作在内存模型上的执行：勾选、改数量、换规格、改服务与参数、购物车级字段，数量按可售量与限购截断。 */
@Component
class CartLineEditor {

    private final CartCatalog catalog;
    private final FieldWhitelist whitelist;
    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;
    private final CartAddPolicy addPolicy;

    CartLineEditor(
            CartCatalog catalog,
            FieldWhitelist whitelist,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions,
            CartAddPolicy addPolicy) {
        this.catalog = catalog;
        this.whitelist = whitelist;
        this.extDefinitions = extDefinitions;
        this.addPolicy = addPolicy;
    }

    void apply(
            CartOwner owner,
            CartModel m,
            CartAction action,
            CartCatalog.Facts facts,
            List<CartAdjustment> adj,
            List<CartModel.Line> removed,
            List<String> removeReasons) {
        switch (action) {
            case CartAction.Select s -> CartChecks.keys(m, s.lineKeys()).forEach(l -> l.selected = true);
            case CartAction.Unselect s -> CartChecks.keys(m, s.lineKeys()).forEach(l -> l.selected = false);
            case CartAction.SelectShop s ->
                m.lines.stream().filter(l -> l.sellerId == s.sellerId()).forEach(l -> l.selected = s.selected());
            case CartAction.SelectAll s -> m.lines.forEach(l -> l.selected = s.selected());
            case CartAction.ChangeQty c -> {
                CartChecks.requireQuantity(c.quantity());
                CartModel.Line l = CartChecks.line(m, c.lineKey());
                l.quantity = c.quantity();
                cap(owner, m, l, facts, adj);
            }
            case CartAction.ChangeSku c -> changeSku(owner, m, c, facts, adj);
            case CartAction.ChangeServices c -> changeServices(owner, m, c, facts, adj);
            case CartAction.ChangeLineAttrs c -> {
                changeLineAttrs(owner, m, c, facts, adj);
            }
            case CartAction.Remove r -> {
                for (CartModel.Line l : CartChecks.keys(m, r.lineKeys())) {
                    m.lines.remove(l);
                    removed.add(l);
                    removeReasons.add("BUYER");
                }
            }
            case CartAction.ClearInvalid c -> {
                for (CartModel.Line l : List.copyOf(m.lines)) {
                    if (facts.invalidReason(l.offerId) != null) {
                        m.lines.remove(l);
                        removed.add(l);
                        removeReasons.add("CLEARED");
                    }
                }
            }
            case CartAction.SetField f -> setField(m, f);
        }
    }

    /**
     * 换规格：只限同产品族、同卖家；目标规格须可加购。目标规格已在购物车（同方案 / 服务 / 参数）则合并数量并删除当前行（MERGED）；
     * 否则原地替换 offer 并按新规格刷新加购价（降价提示以换规格时的价格为基准）。游客行键由内容派生，需要重算。
     */
    void changeSku(
            CartOwner owner, CartModel m, CartAction.ChangeSku c, CartCatalog.Facts facts, List<CartAdjustment> adj) {
        CartModel.Line l = CartChecks.line(m, c.lineKey());
        if (l.offerId == c.newOfferId()) {
            return;
        }
        OfferSnapshotView from = facts.offers().get(l.offerId);
        OfferSnapshotView to = facts.offers().get(c.newOfferId());
        if (to == null || from == null || to.familyId() != from.familyId() || to.sellerId() != from.sellerId()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.sameItemOption"));
        }
        MessageText notAllowed = addPolicy.addVerdict(to, facts, to.offerId());
        if (notAllowed != null) {
            throw new BizException(TradeError.TRADE_CART_NOT_ALLOWED, notAllowed);
        }
        // 保留新规格同样支持的买家属性，不支持的移除并提示（专题“模型扩展与打标”§7）
        Map<String, String> kept =
                com.yuanyuan.trade.domain.LineAttrs.retainSupported(extDefinitions.all(), to, l.extAttrs);
        if (kept.size() != l.extAttrs.size()) {
            adj.add(CartAdjustment.keyed(l.lineKey, "ATTR_DROPPED", MessageText.of("cart.adjustment.ATTR_DROPPED")));
        }
        l.extAttrs = kept;
        l.attrKey = TradeKeys.attrKey(kept);
        Optional<CartModel.Line> target = m.find(to.offerId(), l.planId, l.serviceKey, l.attrKey);
        if (target.isPresent()) {
            CartModel.Line t = target.get();
            t.quantity = t.quantity.plus(l.quantity);
            m.lines.remove(l);
            adj.add(CartAdjustment.keyed(t.lineKey, "MERGED", MessageText.of("cart.adjustment.MERGED.option")));
            cap(owner, m, t, facts, adj);
            return;
        }
        l.offerId = to.offerId();
        l.productId = to.productId();
        l.addPrice = facts.prices().get(to.offerId()).unitPrice();
        if (owner.userId() == null) {
            l.lineKey = CartModel.guestKey(l);
        }
        cap(owner, m, l, facts, adj);
    }

    /** ChangeLineAttrs：修改后与已有行的 attr_key 相同则合并。 */
    void changeLineAttrs(
            CartOwner owner,
            CartModel m,
            CartAction.ChangeLineAttrs c,
            CartCatalog.Facts facts,
            List<CartAdjustment> adj) {
        CartModel.Line l = CartChecks.line(m, c.lineKey());
        OfferSnapshotView o = facts.offers().get(l.offerId);
        if (o == null) {
            throw new BizException(
                    TradeError.TRADE_CART_NOT_ALLOWED,
                    MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "unavailable"));
        }
        Map<String, String> attrs =
                com.yuanyuan.trade.domain.LineAttrs.requireValid(extDefinitions.all(), o, c.extAttrs());
        String key = TradeKeys.attrKey(attrs);
        Optional<CartModel.Line> same =
                m.find(l.offerId, l.planId, l.serviceKey, key).filter(x -> x != l);
        if (same.isPresent()) {
            same.get().quantity = same.get().quantity.plus(l.quantity);
            m.lines.remove(l);
            adj.add(CartAdjustment.keyed(same.get().lineKey, "MERGED", MessageText.of("cart.adjustment.MERGED")));
            cap(owner, m, same.get(), facts, adj);
            return;
        }
        l.extAttrs = attrs;
        l.attrKey = key;
        if (owner.userId() == null) {
            l.lineKey = CartModel.guestKey(l);
        }
    }

    /** CHANGE_SERVICES：整体替换可选服务（规范化后有被去掉的记 SERVICE_DROPPED）；改完撞上同服务组合的行则合并数量（MERGED）。 */
    void changeServices(
            CartOwner owner,
            CartModel m,
            CartAction.ChangeServices c,
            CartCatalog.Facts facts,
            List<CartAdjustment> adj) {
        CartModel.Line l = CartChecks.line(m, c.lineKey());
        OfferSnapshotView o = facts.offers().get(l.offerId);
        List<OfferServiceView> bound = o == null || o.services() == null ? List.of() : o.services();
        List<Long> wanted = c.serviceOfferIds() == null ? List.of() : c.serviceOfferIds();
        List<Long> next = ServiceSelection.normalize(bound, wanted);
        if (next.size() != wanted.size()) {
            adj.add(CartAdjustment.keyed(
                    c.lineKey(), "SERVICE_DROPPED", MessageText.of("cart.adjustment.SERVICE_DROPPED")));
        }
        String key = TradeKeys.serviceKey(next);
        Optional<CartModel.Line> same = m.lines.stream()
                .filter(x -> x != l
                        && x.offerId == l.offerId
                        && x.planId == l.planId
                        && key.equals(x.serviceKey)
                        && java.util.Objects.equals(x.attrKey, l.attrKey))
                .findFirst();
        if (same.isPresent()) {
            same.get().quantity = same.get().quantity.plus(l.quantity);
            m.lines.remove(l);
            adj.add(CartAdjustment.keyed(same.get().lineKey, "MERGED", MessageText.of("cart.adjustment.MERGED")));
            cap(owner, m, same.get(), facts, adj);
            return;
        }
        l.serviceOfferIds = next;
        l.serviceKey = key;
    }

    /**
     * 购物车级字段：cartAttrs.{code}（整单留言等）与 sellerAttrs.{sellerId}.{code}（按卖家的配送备注），路径须在白名单内，空值表示删除。
     * 创建结算会话时 cartAttrs 带入订单级属性，sellerAttrs 带入该卖家的分组参数（CheckoutService.withSellerAttrs）。
     */
    void setField(CartModel m, CartAction.SetField f) {
        String path = f.path();
        whitelist.validate(path, f.value()).ifPresent(reason -> {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, reason);
        });
        String value = f.value() == null ? "" : f.value();
        if (path.startsWith("cartAttrs.")) {
            String code = path.substring("cartAttrs.".length());
            if (value.isEmpty()) {
                m.cartAttrs.remove(code);
            } else {
                m.cartAttrs.put(code, value);
            }
            return;
        }
        if (path.startsWith("sellerAttrs.")) {
            String rest = path.substring("sellerAttrs.".length());
            int dot = rest.indexOf('.');
            String seller = rest.substring(0, dot);
            String code = rest.substring(dot + 1);
            Map<String, String> attrs = m.sellerAttrs.computeIfAbsent(seller, k -> new LinkedHashMap<>());
            if (value.isEmpty()) {
                attrs.remove(code);
                if (attrs.isEmpty()) {
                    m.sellerAttrs.remove(seller);
                }
            } else {
                attrs.put(code, value);
            }
            return;
        }
        throw new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.fieldNotChangeable"));
    }

    /** 按可售量与限购上限截断数量并记 QTY_CAPPED_STOCK / QTY_CAPPED_LIMIT；上限为 0 时保留数量，行显示为失效（缺货 / 限购已满）。 */
    void cap(CartOwner owner, CartModel m, CartModel.Line l, CartCatalog.Facts facts, List<CartAdjustment> adj) {
        Quantity stockCap = facts.stockCap(l.offerId);
        PurchaseLimitService.LineVerdict v =
                catalog.limits(owner.userId(), List.of(l), facts).get(l.lineKey);
        Quantity limitCap = v == null ? null : v.maxPurchasable();
        // 限购按 offer 计：同 offer 的其他行（不同方案 / 参数）已占用的数量要从本行可买额度中扣除
        if (limitCap != null) {
            for (CartModel.Line other : m.lines) {
                if (other != l && other.offerId == l.offerId) {
                    limitCap = limitCap.minus(other.quantity);
                }
            }
        }
        // 取两者中更紧的上限，并据此决定提示文案是“库存只剩 N”还是“限购 N”
        boolean stockBinding = stockCap != null && (limitCap == null || stockCap.compareTo(limitCap) <= 0);
        Quantity max = stockBinding ? stockCap : limitCap;
        if (max == null || !max.isPositive() || l.quantity.compareTo(max) <= 0) {
            return;
        }
        l.quantity = max;
        adj.add(
                stockBinding
                        ? CartAdjustment.keyed(
                                l.lineKey,
                                "QTY_CAPPED_STOCK",
                                MessageText.of("cart.adjustment.QTY_CAPPED_STOCK", String.valueOf(max)))
                        : CartAdjustment.keyed(
                                l.lineKey,
                                "QTY_CAPPED_LIMIT",
                                MessageText.of("cart.adjustment.QTY_CAPPED_LIMIT", String.valueOf(max))));
    }
}
