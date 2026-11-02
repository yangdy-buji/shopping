package com.yuanyuan.trade.domain;

import java.math.BigDecimal;

/**
 * 改地址的子单费用差额与退款拆分（专题“交易状态机与钱货一致性”§8.2；“价格与金额一致性”§5.1 改地址差额退款）。纯函数。
 *
 * <ul>
 *   <li>商品价与优惠不重算；运费按新地址重算，运费优惠不超过新运费（也不超过原优惠）：newPromo = −min(|oldPromo|, newFreight)
 *   <li>按三个桶比较：运费净额（运费 + 运费优惠）、税、州规定费用；合计增加 → 拒绝（一期不补款）
 *   <li>合计减少 → 退款额 = −合计；按 运费净额 → 税 → 州规定费用 的顺序分到减少的桶（某桶增加时用其他桶的减少抵消，退款账本只记减少）
 *   <li>运费净额桶的分配 x 拆为 FREIGHT 与 SHIPPING_PROMO 两条：SHIPPING_PROMO = oldPromo − newPromo（≤ 0，优惠变小），FREIGHT = x − SHIPPING_PROMO
 * </ul>
 * “旧值”在第一次改地址时取下单金额明细，之后取上一次改地址后的新值（order_address_change.fee_diffs 留存）。
 */
public final class AddressChangeMath {

    private AddressChangeMath() {}

    /**
     * @param shippingPromo 运费优惠（≤ 0）
     * @param tax 行税 + 运费税
     * @param fee 州规定费用
     */
    public record Amounts(BigDecimal freight, BigDecimal shippingPromo, BigDecimal tax, BigDecimal fee) {
        public BigDecimal total() {
            return freight.add(shippingPromo).add(tax).add(fee);
        }
    }

    /**
     * @param freightDiff 运费净额差（负数 = 减少）
     * @param taxDiff 税 + 州规定费用差
     * @param refund 应退（≥ 0）
     * @param freightRefund / promoRefund / taxRefund / feeRefund 退款账本各组件金额（与金额明细同号；之和 = refund）
     */
    public record Diff(
            Amounts before,
            Amounts after,
            BigDecimal freightDiff,
            BigDecimal taxDiff,
            boolean increased,
            BigDecimal refund,
            BigDecimal freightRefund,
            BigDecimal promoRefund,
            BigDecimal taxRefund,
            BigDecimal feeRefund) {}

    public static Diff diff(Amounts before, BigDecimal newFreight, BigDecimal newTax, BigDecimal newFee) {
        BigDecimal promoCap = before.shippingPromo().abs().min(newFreight.max(BigDecimal.ZERO));
        BigDecimal newPromo = promoCap.negate();
        Amounts after = new Amounts(newFreight, newPromo, newTax, newFee);
        BigDecimal dFreight = newFreight.add(newPromo).subtract(before.freight().add(before.shippingPromo()));
        BigDecimal dTax = newTax.subtract(before.tax());
        BigDecimal dFee = newFee.subtract(before.fee());
        BigDecimal total = dFreight.add(dTax).add(dFee);
        boolean increased = total.signum() > 0;
        BigDecimal refund = increased ? BigDecimal.ZERO : total.negate();
        BigDecimal remaining = refund;
        BigDecimal x = remaining.min(dFreight.negate().max(BigDecimal.ZERO));
        remaining = remaining.subtract(x);
        BigDecimal t = remaining.min(dTax.negate().max(BigDecimal.ZERO));
        remaining = remaining.subtract(t);
        BigDecimal f = remaining.min(dFee.negate().max(BigDecimal.ZERO));
        BigDecimal promoRefund = BigDecimal.ZERO;
        BigDecimal freightRefund = BigDecimal.ZERO;
        if (x.signum() > 0) {
            promoRefund = before.shippingPromo().subtract(newPromo);
            freightRefund = x.subtract(promoRefund);
        }
        return new Diff(before, after, dFreight, dTax.add(dFee), increased, refund, freightRefund, promoRefund, t, f);
    }
}
