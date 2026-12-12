package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 由上下文中的明细组装 {@link PriceResult}：金额只来自明细之和（行实付 = 该行全部明细之和；子单实付 = Σ 行实付 + 子单级明细之和；
 * 父单应付 = 全部明细之和），不另算，从结构上保证恒等式。行级明细补上所在分组的 groupKey。
 * 只做汇总，不做校验；校验见 {@link PriceValidator}（{@link SummaryStep} 调用）。
 *
 * <p>金额结构（专题“价格与金额一致性”§4.3）：
 * <ul>
 *   <li>行实付 = ITEM_PRICE − 行级优惠（ORDER_PROMO / COUPON / GIFT_PROMO / ITEM_PROMO，明细为负数）+ 行级 TAX；它是售后可退上限。</li>
 *   <li>子单应付 = Σ 行实付 + FREIGHT − SHIPPING_PROMO + 运费税（子单级 TAX）+ REGULATORY_FEE（州规定费用，如 CO 零售配送费）。</li>
 *   <li>父单应付 = 全部明细之和 = Σ 子单应付（父单一次支付）。</li>
 * </ul>
 * 行级明细带 lineKey，子单级明细（运费、运费优惠、运费税、州规定费用）lineKey 为空、只带 groupKey。
 */
public final class PriceResultAssembler {

    /** 行级优惠组件（负数）；discountAmount 取其相反数。 */
    static final Set<AmountComponent> LINE_DISCOUNTS = EnumSet.of(
            AmountComponent.ORDER_PROMO,
            AmountComponent.COUPON,
            AmountComponent.GIFT_PROMO,
            AmountComponent.ITEM_PROMO);

    private PriceResultAssembler() {}

    public static PriceResult assemble(PriceContext ctx) {
        Money zero = Money.zero(ctx.currency());
        Map<String, String> lineGroup = lineGroupIndex(ctx);
        List<AmountDetail> details = new ArrayList<>(ctx.details().size());
        for (AmountDetail d : ctx.details()) {
            details.add(withGroup(d, lineGroup));
        }

        Map<String, PriceResult.LineResult> lineResults = new LinkedHashMap<>();
        for (PriceLine l : ctx.lines()) {
            lineResults.put(l.lineKey(), lineResult(l, details, lineGroup, zero));
        }

        List<PriceResult.GroupResult> groups = new ArrayList<>();
        for (SplitGroup g : ctx.groups()) {
            groups.add(groupResult(g, lineResults, details, zero));
        }

        Map<String, String> calcIds = new LinkedHashMap<>();
        boolean estimated = false;
        if (ctx.taxResult().isPresent()) {
            TaxResult tax = ctx.taxResult().get();
            estimated = tax.estimated();
            for (TaxResult.GroupTax gt : tax.groups()) {
                if (gt.calculationId() != null && !gt.calculationId().isBlank()) {
                    calcIds.put(gt.groupKey(), gt.calculationId());
                }
            }
        }
        PromotionQuote quote = ctx.promotionQuote().orElse(null);
        return new PriceResult(
                ctx.mode(),
                List.copyOf(lineResults.values()),
                List.copyOf(groups),
                totals(details, zero),
                List.copyOf(details),
                List.copyOf(ctx.warnings()),
                Map.copyOf(calcIds),
                estimated,
                quote == null ? null : quote.quoteId(),
                quote == null ? null : quote.promotionVersionDigest());
    }

    /** 一行的结果：该行全部明细按组件累计，行实付 = 商品 − 行级优惠 + 行级税。 */
    private static PriceResult.LineResult lineResult(
            PriceLine l, List<AmountDetail> details, Map<String, String> lineGroup, Money zero) {
        Money item = zero;
        Money discount = zero;
        Money tax = zero;
        for (AmountDetail d : details) {
            if (!l.lineKey().equals(d.lineKey())) {
                continue;
            }
            if (d.component() == AmountComponent.ITEM_PRICE) {
                item = item.plus(d.amount());
            } else if (d.component() == AmountComponent.TAX) {
                tax = tax.plus(d.amount());
            } else if (LINE_DISCOUNTS.contains(d.component())) {
                discount = discount.minus(d.amount());
            }
        }
        return new PriceResult.LineResult(
                l.lineKey(),
                l.itemType(),
                l.parentLineKey(),
                lineGroup.get(l.lineKey()),
                l.offerId(),
                l.productId(),
                l.unitPrice(),
                l.regularPrice(),
                l.priceSource(),
                l.priceVersion(),
                item,
                discount,
                tax,
                item.minus(discount).plus(tax));
    }

    /** 一个子单的结果：行金额取所含行之和，运费、运费优惠、运费税、州规定费用取子单级明细；子单应付 = Σ 行实付 + 运费 − 运费优惠 + 运费税 + 规定费用。 */
    private static PriceResult.GroupResult groupResult(
            SplitGroup g, Map<String, PriceResult.LineResult> lineResults, List<AmountDetail> details, Money zero) {
        Money item = zero;
        Money discount = zero;
        Money lineTax = zero;
        Money linePay = zero;
        for (String key : g.lineKeys()) {
            PriceResult.LineResult lr = lineResults.get(key);
            if (lr != null) {
                item = item.plus(lr.itemAmount());
                discount = discount.plus(lr.discountAmount());
                lineTax = lineTax.plus(lr.taxAmount());
                linePay = linePay.plus(lr.payAmount());
            }
        }
        Money freight = groupSum(details, g.groupKey(), AmountComponent.FREIGHT, zero);
        Money shippingDiscount = groupSum(details, g.groupKey(), AmountComponent.SHIPPING_PROMO, zero)
                .negate();
        Money freightTax = groupSum(details, g.groupKey(), AmountComponent.TAX, zero);
        Money fee = groupSum(details, g.groupKey(), AmountComponent.REGULATORY_FEE, zero);
        return new PriceResult.GroupResult(
                g.groupKey(),
                g.sellerId(),
                item,
                discount,
                freight,
                shippingDiscount,
                freightTax,
                fee,
                lineTax.plus(freightTax),
                linePay.plus(freight).minus(shippingDiscount).plus(freightTax).plus(fee));
    }

    /** 父单合计：全部明细之和为应付，按组件分别累计（其余组件都算优惠）。 */
    private static PriceResult.Totals totals(List<AmountDetail> details, Money zero) {
        Money totalItem = zero;
        Money totalDiscount = zero;
        Money totalFreight = zero;
        Money totalShippingDiscount = zero;
        Money totalTax = zero;
        Money totalFee = zero;
        Money totalPay = zero;
        for (AmountDetail d : details) {
            totalPay = totalPay.plus(d.amount());
            switch (d.component()) {
                case ITEM_PRICE -> totalItem = totalItem.plus(d.amount());
                case FREIGHT -> totalFreight = totalFreight.plus(d.amount());
                case SHIPPING_PROMO -> totalShippingDiscount = totalShippingDiscount.minus(d.amount());
                case TAX -> totalTax = totalTax.plus(d.amount());
                case REGULATORY_FEE -> totalFee = totalFee.plus(d.amount());
                default -> totalDiscount = totalDiscount.minus(d.amount());
            }
        }
        return new PriceResult.Totals(
                totalItem, totalDiscount, totalFreight, totalShippingDiscount, totalTax, totalFee, totalPay);
    }

    /** lineKey → groupKey；一行理论上只属于一个分组（SplitPlanner / PriceValidator 保证），putIfAbsent 只是防御性取第一个。 */
    static Map<String, String> lineGroupIndex(PriceContext ctx) {
        Map<String, String> index = new LinkedHashMap<>();
        for (SplitGroup g : ctx.groups()) {
            for (String key : g.lineKeys()) {
                index.putIfAbsent(key, g.groupKey());
            }
        }
        return index;
    }

    private static AmountDetail withGroup(AmountDetail d, Map<String, String> lineGroup) {
        if (d.lineKey() == null || d.groupKey() != null || !lineGroup.containsKey(d.lineKey())) {
            return d;
        }
        return new AmountDetail(
                d.lineKey(),
                lineGroup.get(d.lineKey()),
                d.component(),
                d.amount(),
                d.bearer(),
                d.sourceType(),
                d.sourceId(),
                d.purpose());
    }

    /** 子单级明细（lineKey 为空）按组件求和。 */
    private static Money groupSum(List<AmountDetail> details, String groupKey, AmountComponent c, Money zero) {
        Money sum = zero;
        for (AmountDetail d : details) {
            if (d.lineKey() == null && groupKey.equals(d.groupKey()) && d.component() == c) {
                sum = sum.plus(d.amount());
            }
        }
        return sum;
    }
}
