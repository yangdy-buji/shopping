package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 拒付金额按子单拆分（交易“拒付败诉按拒付金额在各行之间按行实付比例拆分后 reverse”；资金与结算 §5“拒付败诉”按子单冲正；变更 iteration-4 #47）。
 * 交易（TaxProvider.reverse 与子单拒付台账）与结算（DISPUTE_LOSS / SALES_TAX_PAYABLE 冲回）共用本类，保证两边的税额逐分一致：
 *
 * <ol>
 *   <li>拒付金额按各子单实付用最大余数法分到子单（{@link Allocator}）；子单按 key 排序后计算，与输入顺序无关
 *   <li>每个子单分到的金额再按“实付 − 税”与“税”两部分的比例拆出税额（同样最大余数法）
 * </ol>
 *
 * 税侧（taxSide）由调用方给出同一口径：TAX + REGULATORY_FEE（即付款凭证贷记 SALES_TAX_PAYABLE 的金额）。
 * 交易按子单的剩余额给出 paid / taxSide（实付 − 已退、税 − 已退税），已部分退款的子单不会把已冲回的税再冲一次；
 * 结算不再自行拆分，取交易台账上的结果（变更 iteration-4 #47 修订）。子单分到的金额超过剩余实付时，税额以剩余税为上限。
 */
public final class DisputeSplit {

    private DisputeSplit() {}

    /**
     * @param key 子单号
     * @param paid 子单实付（≥ 0）
     * @param taxSide 其中税与州规定费用（0 ≤ taxSide ≤ paid）
     */
    public record Share(String key, Money paid, Money taxSide) {
        public Share {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(paid, "paid");
            Objects.requireNonNull(taxSide, "taxSide");
            if (paid.isNegative() || taxSide.isNegative() || taxSide.compareTo(paid) > 0) {
                throw new IllegalArgumentException(
                        "invalid share " + key + ": paid " + paid.toPlainString() + ", tax " + taxSide.toPlainString());
            }
        }
    }

    /** @param tax amount 中的税与州规定费用部分 */
    public record Part(String key, Money amount, Money tax) {}

    /**
     * @param disputeAmount 拒付金额（≥ 0）
     * @return 与排序后的 shares 一一对应；各 amount 之和 = disputeAmount
     * @throws IllegalArgumentException shares 为空、实付全为 0 或拒付金额为负
     */
    public static List<Part> split(Money disputeAmount, List<Share> shares) {
        Objects.requireNonNull(disputeAmount, "disputeAmount");
        Objects.requireNonNull(shares, "shares");
        if (disputeAmount.isNegative()) {
            throw new IllegalArgumentException("dispute amount must not be negative");
        }
        if (shares.isEmpty()) {
            throw new IllegalArgumentException("no shares");
        }
        List<Share> sorted = new ArrayList<>(shares);
        sorted.sort(Comparator.comparing(Share::key));
        List<BigDecimal> weights = sorted.stream().map(s -> s.paid().amount()).toList();
        List<Money> amounts = Allocator.allocate(disputeAmount, weights);
        List<Part> out = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            Share s = sorted.get(i);
            Money a = amounts.get(i);
            Money tax = Money.zero(disputeAmount.currency());
            if (!a.isZero() && !s.taxSide().isZero()) {
                Money nonTax = s.paid().minus(s.taxSide());
                tax = nonTax.isZero()
                        ? a
                        : Allocator.allocate(
                                        a, List.of(nonTax.amount(), s.taxSide().amount()))
                                .get(1);
                // 拒付金额超过剩余实付（部分退款后买家仍按原额拒付）时，税额不超过剩余税：多出的部分没有可冲回的税
                if (tax.compareTo(s.taxSide()) > 0) {
                    tax = s.taxSide();
                }
            }
            out.add(new Part(s.key(), a, tax));
        }
        return out;
    }
}
