package com.yuanyuan.promotion.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.pricing.core.Allocator;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponStatus;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi.AppliedPromo;
import com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption;
import com.yuanyuan.promotion.api.PromotionCalcApi.FreightAllocation;
import com.yuanyuan.promotion.api.PromotionCalcApi.FreightGroup;
import com.yuanyuan.promotion.api.PromotionCalcApi.LineAllocation;
import com.yuanyuan.promotion.api.PromotionCalcApi.Nudge;
import com.yuanyuan.promotion.api.PromotionCalcApi.PromoCodeOutcome;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteLine;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult;
import com.yuanyuan.promotion.api.PromotionCalcApi.Selection;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.promotion.api.UnusableReason;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 营销计算（设计“计算顺序与叠加”，纯函数，无副作用）：
 * <ol>
 *   <li>30 满减：按卖家取命中最高一档、优惠最大的一个活动（相同取 priority 高、id 小），按参与行 ITEM_PRICE 用 Allocator 分摊</li>
 *   <li>40 商品券：门槛按满减后的参与金额判断；百分比券按满减后金额计算并封顶；按适用行“ITEM_PRICE − 已分摊满减”分摊。
 *       “不与满减同享”的券选用时该卖家的满减不再生效（自动选优比较“满减 + 可叠加券”与“只用该券”）</li>
 *   <li>55 运费优惠：同一卖家满包邮与运费券二选一取更优；门槛按优惠后的商品金额（同一卖家各分组累计）判断，优惠按各分组基础运费分摊</li>
 * </ol>
 * 一笔订单最多 1 张商品券 + 1 张运费券（Selection 两个槽位），满减与包邮按卖家各 1 个。DISPLAY 只算满减与券预估；CART 不算运费优惠；
 * CONFIRM / SUBMIT 完整计算。自动选优的平局规则固定（优惠增益降序 → validTo 升序 → 已领优先 → id 升序），CONFIRM 与 SUBMIT 选中同一张券。
 * 买赠（GIFT）不在迭代 3（变更 iteration-3 #60）。
 */
public final class QuoteEngine {

    public static final String REF_PROMOTION = "PROMOTION";

    private QuoteEngine() {}

    /**
     * @param ownOrderNo 锁定时的父单号：被本父单锁定的券视为可用（lock 幂等重放）
     * @param facts lineKey → 类目路径与品牌，可缺
     * @param coupons 商品券与运费券候选（含有效优惠码的虚拟券）
     * @param codeCandidate 有效优惠码对应的候选（也在 coupons 中），买家输入即优先采用
     */
    public record Input(
            QuoteMode mode,
            Instant now,
            String ownOrderNo,
            Currency currency,
            List<QuoteLine> lines,
            List<FreightGroup> freights,
            Map<String, LineFacts> facts,
            List<PromotionRule> promotions,
            List<CouponCandidate> coupons,
            CouponCandidate codeCandidate,
            Selection selection,
            PromoCodeOutcome promoCode,
            String quoteId) {}

    /** 满减命中。 */
    record ThresholdHit(PromotionRule rule, List<String> keys, Money eligible, Money discount) {}

    /** 券评估结果；discount 仅 usable 时有意义。 */
    record CouponEval(
            CouponCandidate c,
            boolean usable,
            UnusableReason reason,
            Money shortfall,
            Money discount,
            Map<String, Money> weights,
            boolean dropsPromo,
            Money gain) {}

    /** 运费优惠命中（满包邮）。 */
    record ShipHit(PromotionRule rule, Map<String, Money> groupFreights, Money discount) {}

    public static QuoteResult quote(Input in) {
        Currency cur = in.currency();
        Money zero = Money.zero(cur);
        List<QuoteLine> lines = in.lines() == null ? List.of() : in.lines();
        Selection sel = in.selection();
        boolean full = in.mode() == QuoteMode.CONFIRM || in.mode() == QuoteMode.SUBMIT;
        Map<String, LineFacts> facts = in.facts() == null ? Map.of() : in.facts();

        Set<Long> sellers = new LinkedHashSet<>();
        lines.forEach(l -> sellers.add(l.sellerId()));

        // 30 满减
        Map<Long, ThresholdHit> promoBySeller = new LinkedHashMap<>();
        for (Long seller : sellers) {
            ThresholdHit best = bestThreshold(in, lines, facts, seller);
            if (best != null) {
                promoBySeller.put(seller, best);
            }
        }

        // 40 商品券
        List<CouponEval> goodsEvals = new ArrayList<>();
        for (CouponCandidate c : candidates(in)) {
            if (!c.shipping()) {
                CouponEval e = evalGoods(in, lines, facts, c, promoBySeller, zero);
                if (e != null) {
                    goodsEvals.add(e);
                }
            }
        }
        CouponEval goods = chooseGoods(in, sel, goodsEvals);
        if (goods != null && goods.dropsPromo()) {
            promoBySeller.remove(goods.c().sellerId());
        }

        List<LineAllocation> lineAllocs = new ArrayList<>();
        List<AppliedPromo> applied = new ArrayList<>();
        Map<String, Money> afterDiscount = new LinkedHashMap<>();
        lines.forEach(l -> afterDiscount.put(l.lineKey(), l.amount()));
        for (ThresholdHit h : promoBySeller.values()) {
            List<BigDecimal> weights = new ArrayList<>();
            for (String k : h.keys()) {
                weights.add(amountOf(lines, k).amount());
            }
            List<Money> parts = Allocator.allocate(h.discount(), weights);
            for (int i = 0; i < h.keys().size(); i++) {
                String k = h.keys().get(i);
                lineAllocs.add(new LineAllocation(
                        k,
                        PromoKind.ORDER_PROMO,
                        REF_PROMOTION,
                        h.rule().id(),
                        parts.get(i),
                        h.rule().bearer(),
                        null));
                afterDiscount.merge(k, parts.get(i), Money::minus);
            }
            applied.add(new AppliedPromo(
                    PromoKind.ORDER_PROMO,
                    REF_PROMOTION,
                    h.rule().id(),
                    h.rule().name(),
                    h.discount(),
                    h.rule().bearer()));
        }
        if (goods != null) {
            List<String> keys = new ArrayList<>(goods.weights().keySet());
            List<BigDecimal> weights =
                    keys.stream().map(k -> goods.weights().get(k).amount()).toList();
            List<Money> parts = Allocator.allocate(goods.discount(), weights);
            CouponCandidate c = goods.c();
            for (int i = 0; i < keys.size(); i++) {
                if (!parts.get(i).isZero()) {
                    lineAllocs.add(new LineAllocation(
                            keys.get(i),
                            PromoKind.COUPON,
                            c.refType(),
                            c.refId(),
                            parts.get(i),
                            c.bearer(),
                            c.purpose() == null ? CouponPurpose.MARKETING : c.purpose()));
                    afterDiscount.merge(keys.get(i), parts.get(i), Money::minus);
                }
            }
            applied.add(
                    new AppliedPromo(PromoKind.COUPON, c.refType(), c.refId(), c.name(), goods.discount(), c.bearer()));
        }

        // 55 运费优惠
        List<FreightAllocation> freightAllocs = new ArrayList<>();
        List<CouponEval> shipEvals = new ArrayList<>();
        List<Nudge> nudges = new ArrayList<>();
        CouponEval shipping = null;
        List<FreightGroup> freights = in.freights() == null ? List.of() : in.freights();
        if (full && !freights.isEmpty()) {
            Map<Long, ShipHit> freeShip = new LinkedHashMap<>();
            for (Long seller : sellers) {
                ShipHit hit = bestFreeShipping(in, lines, facts, freights, afterDiscount, seller, nudges);
                if (hit != null) {
                    freeShip.put(seller, hit);
                }
            }
            for (CouponCandidate c : candidates(in)) {
                if (c.shipping()) {
                    shipEvals.add(evalShipping(in, lines, facts, freights, afterDiscount, c, freeShip, zero));
                }
            }
            shipEvals.removeIf(Objects::isNull);
            shipping = chooseShipping(in, sel, shipEvals);
            for (Long seller : sellers) {
                if (shipping != null && shipping.c().sellerId() == seller) {
                    CouponCandidate c = shipping.c();
                    allocateFreight(
                            freightAllocs, shipping.weights(), shipping.discount(), c.refType(), c.refId(), c.bearer());
                    applied.add(new AppliedPromo(
                            PromoKind.SHIPPING_PROMO,
                            c.refType(),
                            c.refId(),
                            c.name(),
                            shipping.discount(),
                            c.bearer()));
                } else if (freeShip.containsKey(seller)) {
                    ShipHit h = freeShip.get(seller);
                    allocateFreight(
                            freightAllocs,
                            h.groupFreights(),
                            h.discount(),
                            REF_PROMOTION,
                            h.rule().id(),
                            h.rule().bearer());
                    applied.add(new AppliedPromo(
                            PromoKind.SHIPPING_PROMO,
                            REF_PROMOTION,
                            h.rule().id(),
                            h.rule().name(),
                            h.discount(),
                            h.rule().bearer()));
                }
            }
        }

        if (in.mode() != QuoteMode.DISPLAY) {
            for (Long seller : sellers) {
                Nudge n = thresholdNudge(in, lines, facts, seller, promoBySeller.get(seller));
                if (n != null) {
                    nudges.add(0, n);
                }
            }
        } else {
            nudges.clear();
        }

        Money total = zero;
        for (AppliedPromo a : applied) {
            total = total.plus(a.amount());
        }
        Selection chosen = new Selection(
                goods == null || goods.c().couponId() == null ? null : goods.c().couponId(),
                shipping == null || shipping.c().couponId() == null
                        ? null
                        : shipping.c().couponId(),
                sel != null && sel.noCoupon(),
                sel == null || sel.giftPicks() == null ? Map.of() : sel.giftPicks());
        return new QuoteResult(
                applied,
                lineAllocs,
                freightAllocs,
                options(goodsEvals),
                options(shipEvals),
                List.of(),
                List.of(),
                chosen,
                nudges,
                in.promoCode(),
                total,
                in.quoteId(),
                digest(in, applied, goods, shipping));
    }

    // ---------------------------------------------------------------- 满减

    private static ThresholdHit bestThreshold(
            Input in, List<QuoteLine> lines, Map<String, LineFacts> facts, long seller) {
        ThresholdHit best = null;
        for (PromotionRule r : in.promotions()) {
            if (r.type() != PromotionType.ORDER_THRESHOLD || r.sellerId() != seller || r.thresholdRules() == null) {
                continue;
            }
            List<String> keys = new ArrayList<>();
            Money eligible = Money.zero(in.currency());
            for (QuoteLine l : lines) {
                if (promotionLine(r, l, facts, seller)) {
                    keys.add(l.lineKey());
                    eligible = eligible.plus(l.amount());
                }
            }
            Tier tier = hitTier(r, eligible);
            if (tier == null || keys.isEmpty()) {
                continue;
            }
            Money discount = tier.discount().min(eligible);
            if (!discount.isPositive() || insufficient(r.budgetRemaining(), discount)) {
                continue;
            }
            ThresholdHit hit = new ThresholdHit(r, keys, eligible, discount);
            if (best == null || better(hit, best)) {
                best = hit;
            }
        }
        return best;
    }

    private static boolean better(ThresholdHit a, ThresholdHit b) {
        int c = a.discount().compareTo(b.discount());
        if (c != 0) {
            return c > 0;
        }
        if (a.rule().priority() != b.rule().priority()) {
            return a.rule().priority() > b.rule().priority();
        }
        return a.rule().id() < b.rule().id();
    }

    static Tier hitTier(PromotionRule r, Money eligible) {
        Tier hit = null;
        for (Tier t : sortedTiers(r)) {
            if (eligible.compareTo(t.threshold()) >= 0) {
                hit = t;
            }
        }
        return hit;
    }

    private static List<Tier> sortedTiers(PromotionRule r) {
        if (r.thresholdRules() == null || r.thresholdRules().tiers() == null) {
            return List.of();
        }
        return r.thresholdRules().tiers().stream()
                .sorted(Comparator.comparing(Tier::threshold))
                .toList();
    }

    private static boolean promotionLine(PromotionRule r, QuoteLine l, Map<String, LineFacts> facts, long seller) {
        return l.sellerId() == seller
                && (r.includeSalePrice() || !l.salePrice())
                && l.amount().isPositive()
                && ScopeMatcher.matches(r.scope(), l, facts.get(l.lineKey()));
    }

    private static Nudge thresholdNudge(
            Input in, List<QuoteLine> lines, Map<String, LineFacts> facts, long seller, ThresholdHit hit) {
        Nudge best = null;
        for (PromotionRule r : in.promotions()) {
            if (r.type() != PromotionType.ORDER_THRESHOLD || r.sellerId() != seller) {
                continue;
            }
            if (hit != null && hit.rule().id() != r.id()) {
                continue;
            }
            Money eligible = Money.zero(in.currency());
            for (QuoteLine l : lines) {
                if (promotionLine(r, l, facts, seller)) {
                    eligible = eligible.plus(l.amount());
                }
            }
            for (Tier t : sortedTiers(r)) {
                if (eligible.lessThan(t.threshold())) {
                    Money shortfall = t.threshold().minus(eligible);
                    if (best == null || shortfall.lessThan(best.shortfall())) {
                        best = new Nudge(
                                PromoKind.ORDER_PROMO,
                                r.id(),
                                shortfall,
                                t.discount(),
                                "Spend $" + shortfall.toPlainString() + " more to save $"
                                        + t.discount().toPlainString());
                    }
                    break;
                }
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- 商品券

    private static List<CouponCandidate> candidates(Input in) {
        return in.coupons() == null ? List.of() : in.coupons();
    }

    /** 状态与有效期原因；null 表示状态可用。 */
    private static UnusableReason stateReason(Input in, CouponCandidate c) {
        if (c.status() == CouponStatus.LOCKED
                && (in.ownOrderNo() == null || !Objects.equals(c.lockedOrderNo(), in.ownOrderNo()))) {
            return UnusableReason.LOCKED_BY_OTHER_ORDER;
        }
        if (c.status() == CouponStatus.EXPIRED
                || (c.validTo() != null && !in.now().isBefore(c.validTo()))) {
            return UnusableReason.EXPIRED;
        }
        if (c.validFrom() != null && in.now().isBefore(c.validFrom())) {
            return UnusableReason.NOT_STARTED;
        }
        return null;
    }

    private static CouponEval evalGoods(
            Input in,
            List<QuoteLine> lines,
            Map<String, LineFacts> facts,
            CouponCandidate c,
            Map<Long, ThresholdHit> promoBySeller,
            Money zero) {
        UnusableReason state = stateReason(in, c);
        if (state != null) {
            return new CouponEval(c, false, state, null, zero, Map.of(), false, zero);
        }
        ThresholdHit hit = promoBySeller.get(c.sellerId());
        boolean drops = hit != null && !c.stackWithThreshold();
        Map<String, Money> promoAlloc = new LinkedHashMap<>();
        if (hit != null && !drops) {
            List<BigDecimal> w =
                    hit.keys().stream().map(k -> amountOf(lines, k).amount()).toList();
            List<Money> parts = Allocator.allocate(hit.discount(), w);
            for (int i = 0; i < hit.keys().size(); i++) {
                promoAlloc.put(hit.keys().get(i), parts.get(i));
            }
        }
        Map<String, Money> weights = new LinkedHashMap<>();
        Money eligible = zero;
        for (QuoteLine l : lines) {
            if (l.sellerId() == c.sellerId() && ScopeMatcher.matches(c.scope(), l, facts.get(l.lineKey()))) {
                Money base = l.amount().minus(promoAlloc.getOrDefault(l.lineKey(), zero));
                if (base.isPositive()) {
                    weights.put(l.lineKey(), base);
                    eligible = eligible.plus(base);
                }
            }
        }
        if (weights.isEmpty()) {
            return new CouponEval(c, false, UnusableReason.OUT_OF_SCOPE, null, zero, Map.of(), false, zero);
        }
        Money threshold = c.threshold() == null ? zero : c.threshold();
        if (eligible.lessThan(threshold)) {
            return new CouponEval(
                    c, false, UnusableReason.THRESHOLD_NOT_MET, threshold.minus(eligible), zero, Map.of(), false, zero);
        }
        Money discount = goodsDiscount(c, eligible, zero);
        if (!discount.isPositive()) {
            return new CouponEval(c, false, UnusableReason.THRESHOLD_NOT_MET, zero, zero, Map.of(), false, zero);
        }
        if (insufficient(c.budgetRemaining(), discount)) {
            return null;
        }
        Money gain = drops ? discount.minus(hit.discount()) : discount;
        return new CouponEval(
                c,
                true,
                drops ? UnusableReason.NOT_STACKABLE_WITH_PROMOTION : null,
                null,
                discount,
                weights,
                drops,
                gain);
    }

    /** 满额减：min(面额, 参与金额)；百分比：参与金额 × 百分比（舍入到分一次）再封顶。 */
    static Money goodsDiscount(CouponCandidate c, Money eligible, Money zero) {
        Money d;
        if (c.type() == CouponType.PERCENT_OFF) {
            if (c.percentOff() == null) {
                return zero;
            }
            d = eligible.times(c.percentOff().movePointLeft(2));
            if (c.maxDiscount() != null) {
                d = d.min(c.maxDiscount());
            }
        } else {
            d = c.faceValue() == null ? zero : c.faceValue();
        }
        return d.min(eligible);
    }

    /** 有效优惠码对应的券优先（买家最后输入的码覆盖手选与“不用券”，变更 #66）；其次手选；再次自动选优。 */
    private static CouponEval chooseGoods(Input in, Selection sel, List<CouponEval> evals) {
        CouponCandidate code = in.codeCandidate();
        if (code != null && !code.shipping()) {
            CouponEval forced = evals.stream()
                    .filter(e -> e.usable() && e.c() == code)
                    .findFirst()
                    .orElse(null);
            if (forced != null) {
                return forced;
            }
        }
        if (sel != null && sel.noCoupon()) {
            return null;
        }
        if (sel != null && sel.couponId() != null) {
            return evals.stream()
                    .filter(e -> e.usable() && sel.couponId().equals(e.c().couponId()))
                    .findFirst()
                    .orElse(null);
        }
        return best(evals);
    }

    private static CouponEval best(List<CouponEval> evals) {
        return evals.stream()
                .filter(e -> e.usable() && e.gain().isPositive())
                .min(Comparator.comparing((CouponEval e) -> e.gain().amount())
                        .reversed()
                        .thenComparing(e -> e.c().validTo(), Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(e -> !e.c().claimed())
                        .thenComparing(e -> e.c().refId()))
                .orElse(null);
    }

    // ---------------------------------------------------------------- 运费优惠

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
            for (QuoteLine l : lines) {
                if (l.sellerId() == seller
                        && (r.includeSalePrice() || !l.salePrice())
                        && ScopeMatcher.matches(r.scope(), l, facts.get(l.lineKey()))) {
                    eligible = eligible.plus(afterDiscount.get(l.lineKey()));
                }
            }
            Money threshold = r.freeShippingRule().threshold() == null
                    ? Money.zero(in.currency())
                    : r.freeShippingRule().threshold();
            if (eligible.lessThan(threshold)) {
                Money shortfall = threshold.minus(eligible);
                if (nudge == null || shortfall.lessThan(nudge.shortfall())) {
                    nudge = new Nudge(
                            PromoKind.SHIPPING_PROMO,
                            r.id(),
                            shortfall,
                            freightSum,
                            "Spend $" + shortfall.toPlainString() + " more for free shipping");
                }
                continue;
            }
            if (insufficient(r.budgetRemaining(), freightSum)) {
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
        UnusableReason state = stateReason(in, c);
        if (state != null) {
            return new CouponEval(c, false, state, null, zero, Map.of(), false, zero);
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
            return new CouponEval(c, false, UnusableReason.OUT_OF_SCOPE, null, zero, Map.of(), false, zero);
        }
        Money threshold = c.threshold() == null ? zero : c.threshold();
        if (eligible.lessThan(threshold)) {
            return new CouponEval(
                    c, false, UnusableReason.THRESHOLD_NOT_MET, threshold.minus(eligible), zero, Map.of(), false, zero);
        }
        Money discount = c.faceValue() == null ? freightSum : c.faceValue().min(freightSum);
        if (!discount.isPositive()) {
            return new CouponEval(c, false, UnusableReason.THRESHOLD_NOT_MET, zero, zero, Map.of(), false, zero);
        }
        if (insufficient(c.budgetRemaining(), discount)) {
            return null;
        }
        ShipHit promo = freeShip.get(c.sellerId());
        Money gain = promo == null ? discount : discount.minus(promo.discount());
        return new CouponEval(c, true, null, null, discount, groups, false, gain);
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
        return best(evals);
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

    // ---------------------------------------------------------------- 通用

    private static List<CouponOption> options(List<CouponEval> evals) {
        return evals.stream()
                .sorted(Comparator.comparing((CouponEval e) -> !e.usable())
                        .thenComparing((CouponEval e) -> e.discount().amount(), Comparator.reverseOrder())
                        .thenComparing(e -> e.c().validTo(), Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(e -> e.c().refId()))
                .map(e -> new CouponOption(
                        e.c().couponId(),
                        e.c().templateId(),
                        e.c().name(),
                        e.c().type(),
                        e.usable(),
                        e.discount(),
                        e.reason(),
                        e.shortfall(),
                        e.c().validTo()))
                .toList();
    }

    private static Money amountOf(List<QuoteLine> lines, String key) {
        for (QuoteLine l : lines) {
            if (l.lineKey().equals(key)) {
                return l.amount();
            }
        }
        throw new IllegalStateException("unknown line " + key);
    }

    private static boolean insufficient(Money remaining, Money discount) {
        return remaining != null && remaining.lessThan(discount);
    }

    /** 命中活动与券模板 version 的摘要（与 quoteId 无关）：SUBMIT 与快照比对变化原因。 */
    static String digest(Input in, List<AppliedPromo> applied, CouponEval goods, CouponEval shipping) {
        List<String> parts = new ArrayList<>();
        for (AppliedPromo a : applied) {
            if (REF_PROMOTION.equals(a.refType())) {
                in.promotions().stream()
                        .filter(p -> p.id() == a.refId())
                        .findFirst()
                        .ifPresent(p -> parts.add("P" + p.id() + ":" + p.version()));
            }
        }
        for (CouponEval e : new CouponEval[] {goods, shipping}) {
            if (e != null) {
                parts.add("T" + e.c().templateId() + ":" + e.c().templateVersion() + ":" + e.c().refType()
                        + e.c().refId());
            }
        }
        if (parts.isEmpty()) {
            return "none";
        }
        parts.sort(Comparator.naturalOrder());
        return Hashes.sha256Hex(String.join(",", parts)).substring(0, 16);
    }
}
