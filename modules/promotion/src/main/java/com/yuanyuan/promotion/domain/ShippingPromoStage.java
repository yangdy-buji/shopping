package com.yuanyuan.promotion.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.pricing.core.Allocator;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi.AppliedPromo;
import com.yuanyuan.promotion.api.PromotionCalcApi.FreightAllocation;
import com.yuanyuan.promotion.api.PromotionCalcApi.FreightGroup;
import com.yuanyuan.promotion.api.PromotionCalcApi.Nudge;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.PromotionCalcApi.Selection;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.UnusableReason;
import com.yuanyuan.promotion.domain.QuoteEngine.CouponEval;
import com.yuanyuan.promotion.domain.QuoteEngine.Input;
import com.yuanyuan.promotion.domain.QuoteEngine.ShipHit;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 计算顺序 55：运费优惠（从 {@link QuoteEngine} 拆出，纯函数）。同一卖家满额包邮与运费券二选一取更优；
 * 门槛按满减与商品券之后的商品金额（同一卖家各分组累计）判断；优惠按各分组基础运费用 Allocator 分摊。
 * 一笔订单最多 1 张运费券（Selection 的 shippingCouponId 槽位），有效优惠码对应的运费券优先。
 */
final class ShippingPromoStage {

    private ShippingPromoStage() {}

    /**
     * @param chosen 选中的运费券（可空）
     * @param evals 全部运费券评估（供券列表展示）
     */
    record Outcome(CouponEval chosen, List<CouponEval> evals, List<FreightAllocation> freightAllocations) {
        static final Outcome NONE = new Outcome(null, List.of(), List.of());
    }

    /** 计算并把命中的运费优惠追加到 applied；包邮未达门槛的差额提示追加到 nudges。 */
    static Outcome apply(
            Input in,
            List<QuoteLine> lines,
            Map<String, LineFacts> facts,
            Set<Long> sellers,
            Map<String, Money> afterDiscount,
            List<Nudge> nudges,
            List<AppliedPromo> applied,
            Money zero) {
        List<FreightGroup> freights = in.freights() == null ? List.of() : in.freights();
        if (freights.isEmpty()) {
            return Outcome.NONE;
        }
        Map<Long, ShipHit> freeShip = new LinkedHashMap<>();
        for (Long seller : sellers) {
            ShipHit hit = bestFreeShipping(in, lines, facts, freights, afterDiscount, seller, nudges);
            if (hit != null) {
                freeShip.put(seller, hit);
            }
        }
        List<CouponEval> evals = new ArrayList<>();
        for (CouponCandidate c : QuoteEngine.candidates(in)) {
            if (c.shipping()) {
                evals.add(evalShipping(in, lines, facts, freights, afterDiscount, c, freeShip, zero));
            }
        }
        evals.removeIf(Objects::isNull);
        CouponEval shipping = chooseShipping(in, in.selection(), evals);
        List<FreightAllocation> allocs = new ArrayList<>();
        for (Long seller : sellers) {
            if (shipping != null && shipping.c().sellerId() == seller) {
                CouponCandidate c = shipping.c();
                allocateFreight(allocs, shipping.weights(), shipping.discount(), c.refType(), c.refId(), c.bearer());
                applied.add(new AppliedPromo(
                        PromoKind.SHIPPING_PROMO, c.refType(), c.refId(), c.name(), shipping.discount(), c.bearer()));
            } else if (freeShip.containsKey(seller)) {
                ShipHit h = freeShip.get(seller);
                PromotionRule r = h.rule();
                allocateFreight(allocs, h.groupFreights(), h.discount(), QuoteEngine.REF_PROMOTION, r.id(), r.bearer());
                applied.add(new AppliedPromo(
                        PromoKind.SHIPPING_PROMO,
                        QuoteEngine.REF_PROMOTION,
                        r.id(),
                        r.name(),
                        h.discount(),
                        r.bearer()));
            }
        }
        return new Outcome(shipping, evals, allocs);
    }

    /**
     * 为一个卖家选最优的包邮活动：活动覆盖该卖家运费为正、配送方式在活动范围内的分组；参与行（按范围与是否含特价）优惠后的金额达到门槛
     * 且预算够付这些运费时可用，减免多的优先，相同时优先级高、id 小的优先。都没达门槛时给差额最小的凑单提示（没有参与行的不提示）。
     */
    private static ShipHit bestFreeShipping(
            Input in,
            List<QuoteLine> lines,
            Map<String, LineFacts> facts,
            List<FreightGroup> freights,
            Map<String, Money> afterDiscount,
            long seller,
            List<Nudge> nudges) {
        ShipHit best = null;
        Nudge nudge = null;
        for (PromotionRule r : in.promotions()) {
            if (r.type() != PromotionType.FREE_SHIPPING || r.sellerId() != seller || r.freeShippingRule() == null) {
                continue;
            }
            Map<String, Money> groups = new LinkedHashMap<>();
            Money freightSum = Money.zero(in.currency());
            Set<String> methods = r.freeShippingRule().shippingMethods();
            for (FreightGroup g : freights) {
                if (g.sellerId() == seller
                        && g.freight() != null
                        && g.freight().isPositive()
                        && (methods == null || methods.isEmpty() || methods.contains(g.shippingMethod()))) {
                    groups.put(g.groupKey(), g.freight());
                    freightSum = freightSum.plus(g.freight());
                }
            }
            if (groups.isEmpty()) {
                continue;
            }
            Money eligible = Money.zero(in.currency());
            boolean participating = false;
            for (QuoteLine l : lines) {
                if (l.sellerId() == seller
                        && (r.includeSalePrice() || !l.salePrice())
                        && ScopeMatcher.matches(r.scope(), l, facts.get(l.lineKey()))) {
                    eligible = eligible.plus(afterDiscount.get(l.lineKey()));
                    participating = true;
                }
            }
            Money threshold = r.freeShippingRule().threshold() == null
                    ? Money.zero(in.currency())
                    : r.freeShippingRule().threshold();
            if (eligible.lessThan(threshold)) {
                if (!participating) {
                    // 没有参与行不提示包邮差额（与满减凑单提示同口径，变更 iteration-5 #730）
                    continue;
                }
                Money shortfall = threshold.minus(eligible);
                if (nudge == null || shortfall.lessThan(nudge.shortfall())) {
                    nudge = Nudge.keyed(
                            PromoKind.SHIPPING_PROMO,
                            r.id(),
                            seller,
                            shortfall,
                            freightSum,
                            MessageText.of("promo.nudge.SHIPPING_PROMO", shortfall.toPlainString()));
                }
                continue;
            }
            if (QuoteEngine.insufficient(r.budgetRemaining(), freightSum)) {
                continue;
            }
            ShipHit hit = new ShipHit(r, groups, freightSum);
            if (best == null
                    || hit.discount().greaterThan(best.discount())
                    || (hit.discount().compareTo(best.discount()) == 0
                            && (r.priority() > best.rule().priority()
                                    || (r.priority() == best.rule().priority()
                                            && r.id() < best.rule().id())))) {
                best = hit;
            }
        }
        if (best == null && nudge != null) {
            nudges.add(nudge);
        }
        return best;
    }

    private static CouponEval evalShipping(
            Input in,
            List<QuoteLine> lines,
            Map<String, LineFacts> facts,
            List<FreightGroup> freights,
            Map<String, Money> afterDiscount,
            CouponCandidate c,
            Map<Long, ShipHit> freeShip,
            Money zero) {
        UnusableReason state = QuoteEngine.stateReason(in, c);
        if (state != null) {
            return new CouponEval(c, false, state, null, zero, Map.of(), Set.of(), zero);
        }
        Money eligible = zero;
        boolean any = false;
        for (QuoteLine l : lines) {
            if (l.sellerId() == c.sellerId() && ScopeMatcher.matches(c.scope(), l, facts.get(l.lineKey()))) {
                eligible = eligible.plus(afterDiscount.get(l.lineKey()));
                any = true;
            }
        }
        Map<String, Money> groups = new LinkedHashMap<>();
        Money freightSum = zero;
        for (FreightGroup g : freights) {
            if (g.sellerId() == c.sellerId()
                    && g.freight() != null
                    && g.freight().isPositive()) {
                groups.put(g.groupKey(), g.freight());
                freightSum = freightSum.plus(g.freight());
            }
        }
        if (!any || groups.isEmpty()) {
            return new CouponEval(c, false, UnusableReason.OUT_OF_SCOPE, null, zero, Map.of(), Set.of(), zero);
        }
        Money threshold = c.threshold() == null ? zero : c.threshold();
        if (eligible.lessThan(threshold)) {
            return new CouponEval(
                    c,
                    false,
                    UnusableReason.THRESHOLD_NOT_MET,
                    threshold.minus(eligible),
                    zero,
                    Map.of(),
                    Set.of(),
                    zero);
        }
        Money discount = c.faceValue() == null ? freightSum : c.faceValue().min(freightSum);
        if (!discount.isPositive()) {
            return new CouponEval(c, false, UnusableReason.THRESHOLD_NOT_MET, zero, zero, Map.of(), Set.of(), zero);
        }
        if (QuoteEngine.insufficient(c.budgetRemaining(), discount)) {
            return null;
        }
        ShipHit promo = freeShip.get(c.sellerId());
        Money gain = promo == null ? discount : discount.minus(promo.discount());
        return new CouponEval(c, true, null, null, discount, groups, Set.of(), gain);
    }

    private static CouponEval chooseShipping(Input in, Selection sel, List<CouponEval> evals) {
        CouponCandidate code = in.codeCandidate();
        if (code != null && code.shipping()) {
            CouponEval forced = evals.stream()
                    .filter(e -> e.usable() && e.gain().isPositive() && e.c() == code)
                    .findFirst()
                    .orElse(null);
            if (forced != null) {
                return forced;
            }
        }
        if (sel != null && sel.noCoupon()) {
            return null;
        }
        if (sel != null && sel.shippingCouponId() != null) {
            return evals.stream()
                    .filter(e -> e.usable()
                            && e.gain().isPositive()
                            && sel.shippingCouponId().equals(e.c().couponId()))
                    .findFirst()
                    .orElse(null);
        }
        return QuoteEngine.best(evals);
    }

    private static void allocateFreight(
            List<FreightAllocation> out,
            Map<String, Money> groups,
            Money discount,
            String refType,
            long refId,
            Bearer bearer) {
        List<String> keys = new ArrayList<>(groups.keySet());
        List<BigDecimal> weights =
                keys.stream().map(k -> groups.get(k).amount()).toList();
        List<Money> parts = Allocator.allocate(discount, weights);
        for (int i = 0; i < keys.size(); i++) {
            if (!parts.get(i).isZero()) {
                out.add(new FreightAllocation(keys.get(i), refType, refId, parts.get(i), bearer));
            }
        }
    }
}
