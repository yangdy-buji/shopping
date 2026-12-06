package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.Allocator;
import com.yuanyuan.pricing.core.DisputeSplit;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 拒付败诉的税务冲回行（交易“TaxProvider SPI：拒付败诉按拒付金额在各行之间按行实付比例拆分后 reverse”；变更 iteration-4 #47）。
 * 子单分到的拒付金额与税额由 pricing-core {@link DisputeSplit} 给出（与结算冲回 SALES_TAX_PAYABLE 同口径），本类再拆到行：
 *
 * <ul>
 *   <li>税额按各行 TAX 明细（加上子单的 REGULATORY_FEE 一份）最大余数分摊；州规定费用那一份不提交税务引擎
 *   <li>应税金额（拒付金额 − 税额）按各行非税明细之和分摊
 *   <li>明细由调用方给余额（原值 − 已退，变更 iteration-4 #47 修订）：已部分退款的行只冲回剩余部分
 *   <li>行键：商品行为 line_key，运费（子单级明细）为 SHIPPING:{子单号}，与提交税务交易时一致
 * </ul>
 */
public final class DisputeTaxLines {

    private DisputeTaxLines() {}

    /**
     * @param itemId 子单级明细（运费、运费优惠、运费税、州规定费用）为 null
     */
    public record Detail(Long itemId, String component, Money amount) {}

    /** @param taxable 应税金额；tax 税额 */
    public record Line(String lineRef, Money taxable, Money tax) {}

    /**
     * @param lineKeys itemId → 订单行 line_key
     * @return 冲回行；没有任何税额时返回空（不调用税务引擎）
     */
    public static List<Line> lines(
            String orderNo, Map<Long, String> lineKeys, List<Detail> details, DisputeSplit.Part part) {
        Money zero = Money.zero(part.amount().currency());
        if (part.tax().isZero()) {
            return List.of();
        }
        Map<String, Money> taxable = new LinkedHashMap<>();
        Map<String, Money> tax = new LinkedHashMap<>();
        Money regFee = zero;
        for (Detail d : details) {
            if ("REGULATORY_FEE".equals(d.component())) {
                regFee = regFee.plus(d.amount());
                continue;
            }
            String ref = d.itemId() == null ? "SHIPPING:" + orderNo : lineKeys.get(d.itemId());
            if (ref == null) {
                continue;
            }
            taxable.putIfAbsent(ref, zero);
            tax.putIfAbsent(ref, zero);
            if ("TAX".equals(d.component())) {
                tax.merge(ref, d.amount(), Money::plus);
            } else {
                taxable.merge(ref, d.amount(), Money::plus);
            }
        }
        List<String> refs = new ArrayList<>(taxable.keySet());
        if (refs.isEmpty()) {
            return List.of();
        }
        List<BigDecimal> taxW = new ArrayList<>();
        for (String r : refs) {
            taxW.add(nonNegative(tax.get(r)));
        }
        taxW.add(nonNegative(regFee));
        if (taxW.stream().allMatch(w -> w.signum() == 0)) {
            return List.of();
        }
        List<Money> taxParts = Allocator.allocate(part.tax(), taxW);
        List<BigDecimal> baseW =
                refs.stream().map(r -> nonNegative(taxable.get(r))).toList();
        Money base = part.amount().minus(part.tax());
        // 明细为余额（原值 − 已退）时，冲回的应税额不超过剩余应税额（拒付额超过剩余实付时多出的部分无可冲回）
        Money baseCap = Money.of(baseW.stream().reduce(BigDecimal.ZERO, BigDecimal::add), base.currency());
        if (base.compareTo(baseCap) > 0) {
            base = baseCap;
        }
        List<Money> baseParts = baseW.stream().allMatch(w -> w.signum() == 0) || base.isZero()
                ? refs.stream().map(r -> zero).toList()
                : Allocator.allocate(base, baseW);
        List<Line> out = new ArrayList<>();
        boolean anyTax = false;
        for (int i = 0; i < refs.size(); i++) {
            Money t = taxParts.get(i);
            Money b = baseParts.get(i);
            if (t.isZero() && b.isZero()) {
                continue;
            }
            anyTax |= !t.isZero();
            out.add(new Line(refs.get(i), b, t));
        }
        return anyTax ? out : List.of();
    }

    private static BigDecimal nonNegative(Money m) {
        return m == null || m.isNegative() ? BigDecimal.ZERO : m.amount();
    }
}
