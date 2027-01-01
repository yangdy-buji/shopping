package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.ActionPermission;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.CheckoutApi;
import com.yuanyuan.trade.api.CheckoutApi.CheckoutLineView;
import com.yuanyuan.trade.api.CheckoutApi.CheckoutResult;
import com.yuanyuan.trade.api.CheckoutApi.CouponOptionView;
import com.yuanyuan.trade.api.CheckoutApi.DeliveryEstimateView;
import com.yuanyuan.trade.api.CheckoutApi.PriceChange;
import com.yuanyuan.trade.api.CheckoutApi.PromoCodeView;
import com.yuanyuan.trade.api.CheckoutApi.SplitGroupView;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.application.pricing.PromoNudges;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.LineAttrs;
import com.yuanyuan.trade.domain.OfferDisplay;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import com.yuanyuan.user.api.RiskApi;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 结算页领域结果的视图组装（从 {@link CheckoutCalculator} 拆出的纯函数）：警告、分组与行、可执行操作、券候选、金额分解、与上一次结果的变化。
 * 结算页组件化协议（专题 09）：前端只按这里给出的 actions 渲染可操作项，不自行判断。
 *
 * <p>这里只做展示组装，不改金额：所有金额直接取计价结果（PriceResult）的行 / 分组 / 合计，保证页面与落单同一口径。
 * 输出由 web-buyer 组装为页面组件树（专题 09 §5）。
 */
final class CheckoutViews {

    private CheckoutViews() {}

    /** 计价警告 + 结算页补充的阻断警告（缺地址、风控 BLOCK / 无人机验证的 CHALLENGE）；阻断类警告在 SUBMIT 时拒绝提交。 */
    static List<PriceWarning> warnings(
            PriceResult r,
            TradePriceContext ctx,
            ReceiverSnapshot receiver,
            RiskApi.RiskAssessment verdict,
            CheckoutSession.Input input,
            Map<String, ExtDefinitionView> defs) {
        List<PriceWarning> warnings = new ArrayList<>(r.warnings());
        // 买家属性：与提交复核（requireLineAttrs）同一判定，CONFIRM 就说清楚，并由结算页行内编辑器补选（变更 iteration-5 #410）
        for (CheckoutSession.LineInput l : input.lines()) {
            OfferSnapshotView o = ctx.facts().offers.get(l.offerId());
            if (o != null
                    && !LineAttrs.check(defs, o, l.extAttrs()).unresolved().isEmpty()) {
                warnings.add(PriceWarnings.of(PriceWarnings.ATTR_REQUIRED, l.lineKey()));
            }
        }
        // 有实物行但未选地址：无法选仓、算运费与税，作为阻断警告，提交时映射为 TRADE_ADDRESS_REQUIRED
        boolean physical = ctx.lines().stream().anyMatch(l -> l.fulfillmentType() == FulfillmentType.PHYSICAL);
        // 自提不要收货地址，要取货人；只能自提的商品填了地址也不能发，不提示补地址；门店不可用时已有 PICKUP_UNAVAILABLE
        boolean pickup = input.activePickup() != null;
        if (physical
                && receiver == null
                && !pickup
                && ctx.facts().pickupOnlyLines.isEmpty()) {
            warnings.add(PriceWarnings.of(PriceWarnings.ADDRESS_REQUIRED, null));
        }
        if (physical && pickup && receiver != null && (blank(receiver.name()) || blank(receiver.phone()))) {
            warnings.add(PriceWarnings.of(PriceWarnings.PICKUP_CONTACT_REQUIRED, null));
        }
        if (verdict != null && verdict.verdict() == RiskApi.RiskVerdict.BLOCK) {
            warnings.add(PriceWarnings.keyed(PriceWarnings.RISK_BLOCKED, null, null, true));
        } else if (verdict != null
                && verdict.verdict() == RiskApi.RiskVerdict.CHALLENGE
                && verdict.challengeProvider() == null) {
            // 迭代 2 没有人机验证：按“稍后再试”提示，提交时拒绝（RISK_CHALLENGE_REQUIRED，变更 iteration-2 #72）
            warnings.add(PriceWarnings.keyed(PriceWarnings.RISK_CHALLENGE, null, null, true));
        }

        return warnings;
    }

    /**
     * 拆单分组视图与行级 / 分组级可执行操作（改数量、换规格、删除行至少留一行、选配送方式、配送备注）。未拆单（如缺地址）时所有行放进一个 G-ALL 分组展示。
     */
    static List<SplitGroupView> groups(
            CheckoutSession.Input input,
            PriceResult r,
            TradePriceContext ctx,
            List<ActionPermission> actions,
            Map<String, ExtDefinitionView> defs) {
        TradePricingFacts facts = ctx.facts();
        Money zero = Money.zero(SiteContext.currency());
        Map<String, PriceResult.LineResult> lineResults = new LinkedHashMap<>();
        r.lines().forEach(l -> lineResults.put(l.lineKey(), l));
        Map<String, CheckoutSession.LineInput> inputs = new HashMap<>();
        input.lines().forEach(l -> inputs.put(l.lineKey(), l));
        List<SplitGroupView> groups = new ArrayList<>();
        long goodsLines =
                ctx.lines().stream().filter(l -> l.itemType() == ItemType.GOODS).count();
        Map<String, PriceResult.GroupResult> groupResults = new HashMap<>();
        r.groups().forEach(g -> groupResults.put(g.groupKey(), g));
        // 同一卖家多个分组只在第一个分组放包邮凑单提示：去重集合跨分组共用
        java.util.Set<Long> hintedSellers = new java.util.HashSet<>();
        for (SplitGroup g : splitGroups(ctx)) {
            List<CheckoutLineView> lines = groupLines(g, ctx, lineResults, inputs, goodsLines, actions, defs);
            groups.add(groupView(g, groupResults.get(g.groupKey()), facts, zero, lines, hintedSellers, actions));
        }
        return groups;
    }

    /** 展示用的拆单分组；未拆单（如缺地址）时所有行放进一个 G-ALL 分组。 */
    private static List<SplitGroup> splitGroups(TradePriceContext ctx) {
        return ctx.groups().isEmpty()
                ? List.of(new SplitGroup(
                        "G-ALL",
                        ctx.lines().isEmpty() ? 0 : ctx.lines().getFirst().sellerId(),
                        FulfillmentType.PHYSICAL,
                        null,
                        null,
                        null,
                        null,
                        null,
                        ctx.lines().stream().map(PriceLine::lineKey).toList()))
                : ctx.groups();
    }

    /** 分组内的行视图，并登记商品行的行级操作（改数量、换规格、删除、改行参数）。 */
    private static List<CheckoutLineView> groupLines(
            SplitGroup g,
            TradePriceContext ctx,
            Map<String, PriceResult.LineResult> lineResults,
            Map<String, CheckoutSession.LineInput> inputs,
            long goodsLines,
            List<ActionPermission> actions,
            Map<String, ExtDefinitionView> defs) {
        TradePricingFacts facts = ctx.facts();
        List<CheckoutLineView> lines = new ArrayList<>();
        for (String key : g.lineKeys()) {
            PriceLine pl = ctx.line(key).orElse(null);
            PriceResult.LineResult lr = lineResults.get(key);
            if (pl == null || lr == null) {
                continue;
            }
            Quantity max = facts.maxPurchasable.get(key);
            lines.add(lineView(pl, lr, facts.offers.get(pl.offerId()), inputs.get(key), max, defs));
            // 赠品、服务行不可单独改数量 / 换规格 / 删除（随主商品与活动规则变化）
            if (pl.itemType() == ItemType.GOODS) {
                lineActions(key, max, goodsLines, actions);
                if (!lines.getLast().attrOptions().isEmpty()
                        || !lines.getLast().unresolvedAttrs().isEmpty()) {
                    actions.add(new ActionPermission("CHANGE_LINE_ATTRS", key, true, null, Map.of()));
                }
            }
        }
        return lines;
    }

    /** 分组视图（发货地、配送方式、运费、预计送达、提示），并登记分组级操作（选配送方式、配送备注）。 */
    private static SplitGroupView groupView(
            SplitGroup g,
            PriceResult.GroupResult gr,
            TradePricingFacts facts,
            Money zero,
            List<CheckoutLineView> lines,
            java.util.Set<Long> hintedSellers,
            List<ActionPermission> actions) {
        List<String> options = facts.shippingOptions.getOrDefault(g.groupKey(), List.of());
        boolean needsShipping = g.fulfillmentType() == FulfillmentType.PHYSICAL;
        TradePricingFacts.Estimate est = facts.estimates.get(g.groupKey());
        StockApi.WarehouseBrief w = g.warehouseId() == null ? null : facts.warehouses.get(g.warehouseId());
        SplitGroupView view = new SplitGroupView(
                g.groupKey(),
                g.sellerId(),
                null,
                g.fulfillmentType(),
                g.deliveryBy(),
                w == null ? null : "Ships from %s".formatted(w.state()),
                needsShipping,
                options,
                g.shippingMethod(),
                gr == null ? zero : gr.freight(),
                est == null
                        ? null
                        : new DeliveryEstimateView(est.earliest(), est.latest(), est.beforeCutoff(), est.carrierCode()),
                lines,
                hintsFor(g.sellerId(), facts, hintedSellers),
                w == null ? null : w.state());
        if (needsShipping && !options.isEmpty()) {
            actions.add(new ActionPermission("SET_SHIPPING", g.groupKey(), true, null, Map.of("options", options)));
        }
        actions.add(new ActionPermission(
                "SET_FIELD",
                "groupAttrs.%s.plat.delivery_note".formatted(g.groupKey()),
                true,
                null,
                Map.of("maxLength", 240)));
        return view;
    }

    private static CheckoutLineView lineView(
            PriceLine pl,
            PriceResult.LineResult lr,
            OfferSnapshotView o,
            CheckoutSession.LineInput in,
            Quantity max,
            Map<String, ExtDefinitionView> defs) {
        return new CheckoutLineView(
                pl.lineKey(),
                pl.itemType(),
                pl.parentLineKey(),
                pl.offerId(),
                pl.productId(),
                o == null ? null : OfferDisplay.title(o),
                o == null ? null : o.image(),
                o == null ? List.of() : OfferDisplay.saleAttrs(o),
                lr.unitPrice(),
                lr.regularPrice(),
                pl.quantity(),
                lr.itemAmount(),
                lr.discountAmount(),
                lr.taxAmount(),
                lr.payAmount(),
                max,
                in == null || in.extAttrs() == null ? Map.of() : in.extAttrs(),
                in == null || o == null ? List.of() : o.extAttrOptions(),
                in == null || o == null
                        ? List.of()
                        : LineAttrs.check(defs, o, in.extAttrs()).unresolved(),
                o == null || o.returnPolicy() == null ? null : o.returnPolicy().returnable(),
                o == null || o.familyId() <= 0 ? null : o.familyId(),
                o == null || o.returnPolicy() == null ? null : o.returnPolicy().qualityHours());
    }

    /** 主商品行的操作：改数量（1 ~ 可购上限）、换规格、删除（至少保留一个主商品行）。 */
    private static void lineActions(String key, Quantity max, long goodsLines, List<ActionPermission> actions) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("min", 1);
        if (max != null) {
            c.put("maxQuantity", max.value().intValue());
        }
        actions.add(new ActionPermission("CHANGE_QTY", key, true, null, c));
        actions.add(new ActionPermission("CHANGE_SKU", key, true, null, Map.of()));
        actions.add(
                goodsLines > 1
                        ? new ActionPermission("REMOVE_LINE", key, true, null, Map.of())
                        : new ActionPermission("REMOVE_LINE", key, false, "At least one item is required.", Map.of()));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** 到店自提视图；自助取件按本次实付金额判断（取件时履约再按同一上限复核）。 */
    static CheckoutApi.PickupView pickup(
            TradePricingFacts.Pickup p,
            boolean pickupOnly,
            CheckoutSession.Input input,
            ReceiverSnapshot receiver,
            PriceBreakdownView price) {
        if (p == null) {
            return null;
        }
        boolean self = p.store() != null
                && p.store().selfService()
                && price.payAmount().compareTo(p.store().selfMaxAmount()) <= 0;
        boolean contact = p.selected() && receiver != null;
        return new CheckoutApi.PickupView(
                p.store(),
                p.selected(),
                p.reason(),
                p.shortLineKeys(),
                self,
                contact ? receiver.name() : null,
                contact ? receiver.phone() : null,
                pickupOnly);
    }

    static CheckoutApi.InstantView instant(TradePricingFacts.Instant i) {
        if (i == null) {
            return null;
        }
        var s = i.store();
        return new CheckoutApi.InstantView(
                i.selected(),
                i.reason(),
                i.lineKeys(),
                s == null ? null : s.name(),
                s == null ? null : s.distanceMeters(),
                s == null ? null : s.fee(),
                s == null ? null : s.minAmount(),
                s == null ? null : s.readyAt());
    }

    /**
     * 换配送方式：现在能选的都列出；选中的已不能用时仍可换成别的。有只能自提的商品时没有快递、即时配送可选；选了自提可改取货人。
     * 自提与即时配送都没有可用门店时没有这个操作。
     */
    static void fulfillModeActions(
            TradePricingFacts.Pickup p,
            TradePricingFacts.Instant i,
            boolean pickupOnly,
            List<ActionPermission> actions) {
        if (p == null && i == null) {
            return;
        }
        List<String> options = new ArrayList<>();
        if (!pickupOnly) {
            options.add("DELIVERY");
        }
        boolean pickupOk = p != null && p.reason() == null;
        if (pickupOk) {
            options.add("PICKUP");
        }
        boolean instantOk = i != null && i.reason() == null;
        if (instantOk) {
            options.add("INSTANT");
        }
        boolean selected = p != null && p.selected() || i != null && i.selected();
        actions.add(new ActionPermission(
                "SET_FULFILL_MODE",
                "fulfillMode",
                !options.isEmpty() && (selected || pickupOk || instantOk),
                pickupOk || instantOk ? null : p != null ? p.reason() : i.reason(),
                Map.of("options", List.copyOf(options))));
        if (p != null && p.selected()) {
            actions.add(new ActionPermission("SET_PICKUP_CONTACT", "pickupContact", true, null, Map.of()));
        }
    }

    /** 会话级可执行操作：地址、优惠码、礼品单字段、选券（已选可移除、不可用带原因）、选券模式；迭代 2 未支持的操作明确返回不可用。 */
    static void sessionActions(
            CheckoutSession.Input input, List<CouponOptionView> couponOptions, List<ActionPermission> actions) {
        actions.add(new ActionPermission("SET_ADDRESS", "address", true, null, Map.of()));
        actions.add(new ActionPermission("APPLY_PROMO_CODE", "promoCode", true, null, Map.of()));
        for (String code : input.promoCodes()) {
            actions.add(new ActionPermission("REMOVE_PROMO_CODE", code, true, null, Map.of()));
        }
        actions.add(new ActionPermission(
                "SET_FIELD", "orderAttrs.plat.gift_order", true, null, Map.of("valueType", "BOOL")));
        actions.add(new ActionPermission(
                "SET_FIELD", "orderAttrs.plat.gift_message", true, null, Map.of("maxLength", 240)));
        for (CouponOptionView o : couponOptions) {
            if (o.selected()) {
                actions.add(new ActionPermission("REMOVE_COUPON", String.valueOf(o.couponId()), true, null, Map.of()));
            } else {
                actions.add(new ActionPermission(
                        "APPLY_COUPON", String.valueOf(o.couponId()), o.usable(), o.unusableReason(), Map.of()));
            }
        }
        actions.add(new ActionPermission(
                "SET_COUPON_MODE",
                "coupon",
                true,
                null,
                Map.of(
                        "mode",
                        input.couponMode() == null ? "AUTO" : input.couponMode().name())));
        actions.add(new ActionPermission("SELECT_GIFT", "*", false, "Not available yet.", Map.of()));
        actions.add(new ActionPermission("TOGGLE_SERVICE", "*", true, null, Map.of()));
        actions.add(new ActionPermission("HOLD_SLOT", "*", true, null, Map.of()));
    }

    /** 已输入的优惠码及其校验结果（营销 quote 的结果；未出现在结果里视为无效）。 */
    static List<PromoCodeView> promoCodes(CheckoutSession.Input input, TradePricingFacts facts) {
        List<PromoCodeView> promoCodes = new ArrayList<>();
        for (String code : input.promoCodes()) {
            TradePricingFacts.PromoOutcome o = facts.promoOutcomes.get(code);
            // 营销给出原因码与文案 key（iteration-4 #292）；没有 key 的结果（测试替身等）原样转述英文
            if (o == null) {
                promoCodes.add(PromoCodeView.keyed(code, false, MessageText.of("promo.code.NOT_VALIDATED")));
            } else if (o.messageKey() != null) {
                promoCodes.add(PromoCodeView.keyed(code, o.valid(), new MessageText(o.messageKey(), o.args())));
            } else {
                promoCodes.add(new PromoCodeView(code, o.valid(), o.message()));
            }
        }
        return promoCodes;
    }

    /** 营销券候选（商品券在前、运费券在后）；优惠码兑换前的虚拟券不列出（在优惠码组件展示）。 */
    static List<CouponOptionView> couponOptions(com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult q) {
        List<CouponOptionView> out = new ArrayList<>();
        if (q == null) {
            return out;
        }
        com.yuanyuan.promotion.api.PromotionCalcApi.Selection chosen = q.chosen();
        List<com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption> all = new ArrayList<>();
        if (q.couponOptions() != null) {
            all.addAll(q.couponOptions());
        }
        if (q.shippingCouponOptions() != null) {
            all.addAll(q.shippingCouponOptions());
        }
        for (com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption o : all) {
            if (o.couponId() == null) {
                continue;
            }
            boolean selected = chosen != null
                    && (o.couponId().equals(chosen.couponId()) || o.couponId().equals(chosen.shippingCouponId()));
            out.add(new CouponOptionView(
                    o.couponId(),
                    o.name(),
                    o.expectedDiscount() == null ? Money.zero(SiteContext.currency()) : o.expectedDiscount(),
                    selected,
                    o.usable(),
                    unusableText(o)));
        }
        return out;
    }

    static String unusableText(com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption o) {
        return unusableText(o, SiteContext.chinaSite());
    }

    /** 券不可用原因，按站点语言（中国站中文，cn-#76）。 */
    static String unusableText(com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption o, boolean cn) {
        if (o.reason() == null) {
            return null;
        }
        if (cn) {
            return switch (o.reason()) {
                case THRESHOLD_NOT_MET ->
                    o.shortfall() != null && o.shortfall().isPositive()
                            ? "再买 ¥" + o.shortfall().toPlainString() + " 可用"
                            : "订单金额未达到使用门槛";
                case OUT_OF_SCOPE -> "订单中没有适用的商品";
                case NOT_STACKABLE_WITH_PROMOTION -> "不能与当前活动同享，使用后将替换活动优惠";
                case NOT_STARTED -> "优惠券还未到使用时间";
                case EXPIRED -> "优惠券已过期";
                case LOCKED_BY_OTHER_ORDER -> "优惠券正在被另一笔订单使用";
            };
        }
        return switch (o.reason()) {
            case THRESHOLD_NOT_MET ->
                o.shortfall() != null && o.shortfall().isPositive()
                        ? "Spend $%s more to use this coupon."
                                .formatted(o.shortfall().toPlainString())
                        : "Your order doesn't meet the minimum spend.";
            case OUT_OF_SCOPE -> "Not valid for items in your order.";
            case NOT_STACKABLE_WITH_PROMOTION ->
                "Can't be combined with the current promotion; using it replaces that discount.";
            case NOT_STARTED -> "This coupon isn't active yet.";
            case EXPIRED -> "This coupon has expired.";
            case LOCKED_BY_OTHER_ORDER -> "This coupon is being used by another order.";
        };
    }

    /**
     * 金额分解：商品金额、促销（满减 + 赠品冲减 + 单品直降）、券、运费、运费优惠、税、州规定费用、应付与“已省”。
     * “已省”= 全部优惠 + 运费优惠 + GOODS 行（标准价 − 限时价）× 数量；限时价是基础价、不产生优惠明细，所以单独加回。
     */
    static PriceBreakdownView breakdown(PriceResult r, TradePriceContext ctx) {
        Money orderPromo = Money.zero(SiteContext.currency());
        Money coupon = Money.zero(SiteContext.currency());
        for (AmountDetail d : r.details()) {
            if (d.component() == AmountComponent.ORDER_PROMO
                    || d.component() == AmountComponent.GIFT_PROMO
                    || d.component() == AmountComponent.ITEM_PROMO) {
                orderPromo = orderPromo.minus(d.amount());
            } else if (d.component() == AmountComponent.COUPON) {
                coupon = coupon.minus(d.amount());
            }
        }
        Money saved = r.totals().discount().plus(r.totals().shippingDiscount());
        for (PriceLine l : ctx.lines()) {
            if (l.regularPrice() != null
                    && l.unitPrice() != null
                    && l.regularPrice().greaterThan(l.unitPrice())
                    && l.itemType() == ItemType.GOODS) {
                saved = saved.plus(
                        l.regularPrice().minus(l.unitPrice()).times(l.quantity().value()));
            }
        }
        PriceResult.Totals t = r.totals();
        return new PriceBreakdownView(
                t.item(),
                orderPromo,
                coupon,
                t.freight(),
                t.shippingDiscount(),
                t.tax(),
                t.regulatoryFee(),
                t.pay(),
                saved);
    }

    /**
     * 与上次计算相比的变化：运费、税、分组、单价（专题 09 §4.3 changes）。前端据此提示买家，不阻断。
     * 分组以 groupKey 集合比较；运费按同一 groupKey 比较；单价只比同 lineKey 且 offer 未变的行（换规格不算价格变化）。
     */
    static List<PriceChange> diff(CheckoutResult previous, List<SplitGroupView> groups, PriceBreakdownView price) {
        List<PriceChange> out = new ArrayList<>();
        // 上次还没有收货地址：运费与税是第一次算出，不是“变化”（买家自测 2026-12-18：填完地址顶部出现 “Shipping +$5.95”）
        if (previous == null || previous.shipTo() == null) {
            return out;
        }
        Map<String, SplitGroupView> old = new HashMap<>();
        previous.groups().forEach(g -> old.put(g.groupKey(), g));
        boolean groupChanged =
                groups.size() != old.size() || groups.stream().anyMatch(g -> !old.containsKey(g.groupKey()));
        if (groupChanged) {
            out.add(PriceChange.keyed("GROUP_CHANGED", null, MessageText.of("price.change.GROUP_CHANGED"), null));
        }
        for (SplitGroupView g : groups) {
            SplitGroupView o = old.get(g.groupKey());
            if (o != null
                    && o.freight() != null
                    && g.freight() != null
                    && !o.freight().equals(g.freight())) {
                Money delta = g.freight().minus(o.freight());
                out.add(PriceChange.keyed(
                        "FREIGHT_CHANGED",
                        null,
                        delta.isPositive()
                                ? MessageText.of("price.change.FREIGHT_CHANGED.increase", delta.toPlainString())
                                : MessageText.of(
                                        "price.change.FREIGHT_CHANGED.decrease",
                                        delta.negate().toPlainString()),
                        delta));
            }
            if (o != null) {
                Map<String, CheckoutLineView> oldLines = new HashMap<>();
                o.lines().forEach(l -> oldLines.put(l.lineKey(), l));
                for (CheckoutLineView l : g.lines()) {
                    CheckoutLineView ol = oldLines.get(l.lineKey());
                    if (ol != null
                            && ol.offerId() == l.offerId()
                            && ol.unitPrice() != null
                            && !ol.unitPrice().equals(l.unitPrice())) {
                        out.add(PriceChange.keyed(
                                "PRICE_CHANGED",
                                l.lineKey(),
                                MessageText.of("price.change.PRICE_CHANGED"),
                                l.unitPrice().minus(ol.unitPrice())));
                    }
                }
            }
        }
        if (previous.price() != null
                && previous.price().tax() != null
                && !previous.price().tax().equals(price.tax())) {
            out.add(PriceChange.keyed(
                    "TAX_CHANGED",
                    null,
                    MessageText.of("price.change.TAX_CHANGED"),
                    price.tax().minus(previous.price().tax())));
        }
        return out;
    }

    /**
     * 包邮凑单提示（变更 iteration-5 #544，iteration-4 #331 的后续）：只有 CONFIRM 算运费优惠才有差额；只给 SHIPPING_PROMO（满减差额在购物车已提示），
     * 同一卖家多个分组只放在第一个分组。
     */
    static List<CartApi.PromoHint> hintsFor(long sellerId, TradePricingFacts facts, java.util.Set<Long> hinted) {
        if (facts == null || facts.quoteResult == null || !hinted.add(sellerId)) {
            return List.of();
        }
        return PromoNudges.bySeller(facts.quoteResult).getOrDefault(sellerId, List.of()).stream()
                .filter(h -> "SHIPPING_PROMO".equals(h.kind()))
                .toList();
    }
}
