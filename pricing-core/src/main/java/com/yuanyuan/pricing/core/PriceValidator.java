package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 计价结果校验（专题“价格与金额一致性”§4.3、§7“SUBMIT 写库前”）：分组覆盖、明细引用与符号、行与子单运费非负、营销分摊之和 = 优惠总额。
 * 金额汇总本身由 {@link PriceResultAssembler} 从明细求和得出，恒等式在结构上成立；这里校验的是输入与落账的一致性。失败抛
 * {@link PricingInvariantException}。
 */
public final class PriceValidator {

    private static final Set<AmountComponent> POSITIVE = EnumSet.of(
            AmountComponent.ITEM_PRICE, AmountComponent.FREIGHT, AmountComponent.TAX, AmountComponent.REGULATORY_FEE);
    private static final Set<AmountComponent> GROUP_LEVEL = EnumSet.of(
            AmountComponent.FREIGHT,
            AmountComponent.SHIPPING_PROMO,
            AmountComponent.TAX,
            AmountComponent.REGULATORY_FEE);

    private PriceValidator() {}

    public static PriceResult validate(PriceContext ctx) {
        Set<String> lineKeys = new HashSet<>();
        for (PriceLine l : ctx.lines()) {
            lineKeys.add(l.lineKey());
            if (ctx.mode() == PricingMode.SUBMIT && l.unitPrice() == null) {
                throw invariant("line has no price at SUBMIT: " + l.lineKey());
            }
        }
        Set<String> groupKeys = ctx.mode().full() ? checkGroups(ctx, lineKeys) : Set.of();

        for (AmountDetail d : ctx.details()) {
            if (POSITIVE.contains(d.component())
                    ? d.amount().isNegative()
                    : d.amount().isPositive()) {
                throw invariant("detail sign: " + d.component() + " " + d.amount());
            }
            if (d.lineKey() != null) {
                if (!lineKeys.contains(d.lineKey())) {
                    throw invariant("detail for unknown line: " + d.lineKey());
                }
            } else if (!GROUP_LEVEL.contains(d.component())) {
                throw invariant("line-level component without lineKey: " + d.component());
            } else if (!groupKeys.contains(d.groupKey())) {
                throw invariant("group detail for unknown group: " + d.groupKey());
            }
        }

        PriceResult result = PriceResultAssembler.assemble(ctx);
        for (PriceResult.LineResult lr : result.lines()) {
            if (lr.discountAmount().greaterThan(lr.itemAmount())
                    || lr.payAmount().isNegative()) {
                throw invariant("line amount negative: " + lr.lineKey());
            }
        }
        for (PriceResult.GroupResult gr : result.groups()) {
            if (gr.shippingDiscount().greaterThan(gr.freight())) {
                throw invariant("shipping discount exceeds freight: " + gr.groupKey());
            }
        }
        ctx.promotionQuote().ifPresent(q -> checkPromotion(ctx, q));
        return result;
    }

    private static Set<String> checkGroups(PriceContext ctx, Set<String> lineKeys) {
        Set<String> groupKeys = new HashSet<>();
        Map<String, String> owner = new HashMap<>();
        for (SplitGroup g : ctx.groups()) {
            if (!groupKeys.add(g.groupKey())) {
                throw invariant("duplicate groupKey: " + g.groupKey());
            }
            for (String key : g.lineKeys()) {
                if (!lineKeys.contains(key)) {
                    throw invariant("group " + g.groupKey() + " has unknown line: " + key);
                }
                if (owner.putIfAbsent(key, g.groupKey()) != null) {
                    throw invariant("line in more than one group: " + key);
                }
            }
        }
        for (String key : lineKeys) {
            if (!owner.containsKey(key)) {
                throw invariant("line not in any group: " + key);
            }
        }
        for (String key : ctx.groupFreights().keySet()) {
            if (!groupKeys.contains(key)) {
                throw invariant("freight for unknown group: " + key);
            }
        }
        return groupKeys;
    }

    /** 营销分摊之和 = 优惠总额（totalDiscount 不含 GIFT_PROMO）。 */
    private static void checkPromotion(PriceContext ctx, PromotionQuote q) {
        Money allocated = Money.zero(ctx.currency());
        for (PromotionQuote.LineAllocation a : q.lineAllocations()) {
            if (a.component() != AmountComponent.GIFT_PROMO) {
                allocated = allocated.plus(a.amount());
            }
        }
        for (PromotionQuote.GroupAllocation a : q.freightAllocations()) {
            allocated = allocated.plus(a.amount());
        }
        Money total = q.totalDiscount() == null ? Money.zero(ctx.currency()) : q.totalDiscount();
        if (allocated.compareTo(total) != 0) {
            throw invariant("promotion allocations " + allocated + " != total discount " + total);
        }
    }

    private static PricingInvariantException invariant(String message) {
        return new PricingInvariantException(message);
    }
}
