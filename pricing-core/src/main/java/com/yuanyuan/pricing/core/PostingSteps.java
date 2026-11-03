package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import java.util.Map;
import java.util.TreeMap;

/**
 * 本库的落账步骤：交易的步骤只把外部结果写进上下文（{@code replaceLine} 写单价、{@code setGroups}、{@code setGroupFreight}、
 * {@code setPromotionQuote}、{@code addLine} 加赠品行、{@code setTaxResult}），金额明细（{@link AmountDetail}）一律由这里在对应步骤的
 * 下一个序号（StepOrder + 1）写入，保证顺序确定、同一组件不被重复落账（迭代 2 设计变更 #50）。
 *
 * <p>交易的步骤不得为 ITEM_PRICE、ORDER_PROMO、GIFT_PROMO、COUPON、FREIGHT、SHIPPING_PROMO、TAX、REGULATORY_FEE 调用 addDetail。
 * 优惠金额在报价视图里是正数，落账时取负；金额为 0 的优惠、运费、税与州规定费用不落账（ITEM_PRICE 例外，0 元服务行也落账）。
 */
public final class PostingSteps {

    /** 有效单价 × 数量（Money.times 按币种精度 HALF_UP，属于“单价 × 数量”，不涉及分摊）。 */
    public static final int ITEM_PRICE = StepOrder.BASE_PRICE + 1;

    public static final int ORDER_PROMOTION = StepOrder.ORDER_PROMOTION + 1;
    public static final int GIFT = StepOrder.GIFT + 1;
    public static final int COUPON = StepOrder.COUPON + 1;
    public static final int FREIGHT = StepOrder.FREIGHT + 1;
    public static final int SHIPPING_PROMOTION = StepOrder.SHIPPING_PROMOTION + 1;
    public static final int TAX = StepOrder.TAX + 1;

    static final String NO_SOURCE = "";

    private PostingSteps() {}

    /** 11：为已写入单价、尚无 ITEM_PRICE 的行落账。 */
    public static final class ItemPricePosting implements PriceStep {
        @Override
        public int order() {
            return ITEM_PRICE;
        }

        @Override
        public void apply(PriceContext ctx) {
            for (PriceLine l : ctx.lines()) {
                if (l.unitPrice() != null && !hasLineDetail(ctx, l.lineKey(), AmountComponent.ITEM_PRICE)) {
                    postItemPrice(ctx, l, l.unitPrice());
                }
            }
        }
    }

    /** 31：满减（ORDER_PROMO），按营销返回的行级分摊落账。 */
    public static final class OrderPromotionPosting implements PriceStep {
        @Override
        public int order() {
            return ORDER_PROMOTION;
        }

        @Override
        public void apply(PriceContext ctx) {
            postLineAllocations(ctx, AmountComponent.ORDER_PROMO);
        }
    }

    /**
     * 36：赠品行以原价入账，再用等额 GIFT_PROMO 冲为 0。赠品行须由交易的 GIFT 步骤（35）按 giftLines 以 giftLineKey 加入
     * （商品快照、税码、重量只有交易能取）；缺行视为程序缺陷。
     */
    public static final class GiftPosting implements PriceStep {
        @Override
        public int order() {
            return GIFT;
        }

        @Override
        public void apply(PriceContext ctx) {
            if (ctx.promotionQuote().isEmpty()) {
                return;
            }
            for (PromotionQuote.GiftLine g : ctx.promotionQuote().get().giftLines()) {
                PriceLine line = ctx.line(g.giftLineKey())
                        .orElseThrow(() -> new PricingInvariantException("gift line not added: " + g.giftLineKey()));
                if (!hasLineDetail(ctx, line.lineKey(), AmountComponent.ITEM_PRICE)) {
                    postItemPrice(ctx, line, g.unitValue());
                }
                Money value = lineSum(ctx, line.lineKey(), AmountComponent.ITEM_PRICE);
                if (!value.isZero()) {
                    ctx.addDetail(new AmountDetail(
                            line.lineKey(),
                            null,
                            AmountComponent.GIFT_PROMO,
                            value.negate(),
                            g.bearer(),
                            "PROMOTION",
                            String.valueOf(g.promotionId()),
                            null));
                }
            }
        }
    }

    /** 41：优惠券（COUPON），带 purpose。 */
    public static final class CouponPosting implements PriceStep {
        @Override
        public int order() {
            return COUPON;
        }

        @Override
        public void apply(PriceContext ctx) {
            postLineAllocations(ctx, AmountComponent.COUPON);
        }
    }

    /** 51：基础运费按子单落账（DISPLAY / CART 不跑）。 */
    public static final class FreightPosting implements PriceStep {
        @Override
        public int order() {
            return FREIGHT;
        }

        @Override
        public boolean enabledFor(PricingMode mode) {
            return mode.full();
        }

        @Override
        public void apply(PriceContext ctx) {
            ctx.groupFreights().forEach((groupKey, fee) -> {
                if (!fee.isZero()) {
                    ctx.addDetail(new AmountDetail(
                            null, groupKey, AmountComponent.FREIGHT, fee, null, "FREIGHT_TEMPLATE", NO_SOURCE, null));
                }
            });
        }
    }

    /** 56：满包邮或运费券（SHIPPING_PROMO），子单级。 */
    public static final class ShippingPromotionPosting implements PriceStep {
        @Override
        public int order() {
            return SHIPPING_PROMOTION;
        }

        @Override
        public boolean enabledFor(PricingMode mode) {
            return mode.full();
        }

        @Override
        public void apply(PriceContext ctx) {
            if (ctx.promotionQuote().isEmpty()) {
                return;
            }
            for (PromotionQuote.GroupAllocation a : ctx.promotionQuote().get().freightAllocations()) {
                if (!a.amount().isZero()) {
                    ctx.addDetail(new AmountDetail(
                            null,
                            a.groupKey(),
                            AmountComponent.SHIPPING_PROMO,
                            a.amount().negate(),
                            a.bearer(),
                            a.refType(),
                            nullToEmpty(a.refId()),
                            null));
                }
            }
        }
    }

    /**
     * 61：行税、运费税（子单级 TAX）与州规定费用（REGULATORY_FEE，sourceId 为费用代码）。TAX 的 sourceId 为该子单的税务计算 ID，
     * 降级估算为空串；估算的分组记非阻断警告 TAX_ESTIMATED。
     */
    public static final class TaxPosting implements PriceStep {
        @Override
        public int order() {
            return TAX;
        }

        @Override
        public boolean enabledFor(PricingMode mode) {
            return mode.full();
        }

        @Override
        public void apply(PriceContext ctx) {
            if (ctx.taxResult().isEmpty()) {
                return;
            }
            TaxResult tax = ctx.taxResult().get();
            Map<String, String> calcByGroup = new TreeMap<>();
            for (TaxResult.GroupTax gt : tax.groups()) {
                calcByGroup.put(gt.groupKey(), nullToEmpty(gt.calculationId()));
            }
            for (String lineKey : tax.taxByLine().keySet()) {
                if (ctx.line(lineKey).isEmpty()) {
                    throw new PricingInvariantException("tax for unknown line: " + lineKey);
                }
            }
            Map<String, String> lineGroup = PriceResultAssembler.lineGroupIndex(ctx);
            for (PriceLine l : ctx.lines()) {
                Money amount = tax.taxByLine().get(l.lineKey());
                if (amount != null && !amount.isZero()) {
                    String group = lineGroup.get(l.lineKey());
                    ctx.addDetail(new AmountDetail(
                            l.lineKey(),
                            group,
                            AmountComponent.TAX,
                            amount,
                            null,
                            "TAX_CALCULATION",
                            group == null ? NO_SOURCE : calcByGroup.getOrDefault(group, NO_SOURCE),
                            null));
                }
            }
            for (TaxResult.GroupTax gt : tax.groups()) {
                if (gt.freightTax() != null && !gt.freightTax().isZero()) {
                    ctx.addDetail(new AmountDetail(
                            null,
                            gt.groupKey(),
                            AmountComponent.TAX,
                            gt.freightTax(),
                            null,
                            "TAX_CALCULATION",
                            nullToEmpty(gt.calculationId()),
                            null));
                }
                if (gt.regulatoryFees() != null) {
                    new TreeMap<>(gt.regulatoryFees()).forEach((code, fee) -> {
                        if (!fee.isZero()) {
                            ctx.addDetail(new AmountDetail(
                                    null,
                                    gt.groupKey(),
                                    AmountComponent.REGULATORY_FEE,
                                    fee,
                                    null,
                                    "REGULATORY_FEE",
                                    code,
                                    null));
                        }
                    });
                }
                if (gt.estimated()) {
                    ctx.warn(PriceWarning.keyed(
                            "TAX_ESTIMATED",
                            "group:" + gt.groupKey(),
                            false,
                            MessageText.of(PriceWarning.key("TAX_ESTIMATED", "group"))));
                }
            }
        }
    }

    static void postItemPrice(PriceContext ctx, PriceLine line, Money unitPrice) {
        ctx.addDetail(new AmountDetail(
                line.lineKey(),
                null,
                AmountComponent.ITEM_PRICE,
                unitPrice.times(line.quantity().value()),
                null,
                line.priceSource(),
                NO_SOURCE,
                null));
    }

    static void postLineAllocations(PriceContext ctx, AmountComponent component) {
        if (ctx.promotionQuote().isEmpty()) {
            return;
        }
        for (PromotionQuote.LineAllocation a : ctx.promotionQuote().get().lineAllocations()) {
            if (a.component() != component || a.amount().isZero()) {
                continue;
            }
            if (ctx.line(a.lineKey()).isEmpty()) {
                throw new PricingInvariantException(component + " allocated to unknown line: " + a.lineKey());
            }
            ctx.addDetail(new AmountDetail(
                    a.lineKey(),
                    null,
                    component,
                    a.amount().negate(),
                    a.bearer(),
                    a.refType(),
                    nullToEmpty(a.refId()),
                    a.purpose()));
        }
    }

    static boolean hasLineDetail(PriceContext ctx, String lineKey, AmountComponent component) {
        for (AmountDetail d : ctx.details()) {
            if (lineKey.equals(d.lineKey()) && d.component() == component) {
                return true;
            }
        }
        return false;
    }

    static Money lineSum(PriceContext ctx, String lineKey, AmountComponent component) {
        Money sum = Money.zero(ctx.currency());
        for (AmountDetail d : ctx.details()) {
            if (lineKey.equals(d.lineKey()) && d.component() == component) {
                sum = sum.plus(d.amount());
            }
        }
        return sum;
    }

    static String nullToEmpty(String s) {
        return s == null ? NO_SOURCE : s;
    }
}
