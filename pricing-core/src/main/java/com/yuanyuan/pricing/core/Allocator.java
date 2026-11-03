package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

/**
 * 最大余数法分摊（专题“价格与金额一致性”§4.4、§6.1）：各行先向下取整到分，剩余的分按小数部分从大到小逐行补 0.01（相同按行顺序）；
 * 结果之和恒等于 total，权重为 0 的行分到 0，total 为负时结果同号。交易、营销、售后共用。
 *
 * <p>例：total = 10.00，权重 1 : 1 : 1 → 精确值各 3.3333333333，向下取整各 3.33，余 1 分补给第一行（余数相同按行顺序）→ 3.34 / 3.33 / 3.33。
 * 用于满减 / 券按行分摊（营销侧）、运费按重量分摊到分组（{@link FreightSplitter}）、拒付按子单拆分（{@link DisputeSplit}）等；
 * 各模块不得自行四舍五入（pricing-core CLAUDE.md“规则”），否则“各行之和 = 总额”的恒等式无法保证。
 */
public final class Allocator {

    /** 精确值的小数位：足以区分到分以下的余数，且与设计 §6.1 一致。 */
    private static final int EXACT_SCALE = 10;

    private static final BigDecimal CENT = new BigDecimal("0.01");

    private Allocator() {}

    /**
     * @param weights 与结果一一对应，不能为负；为空或全为 0 时抛 IllegalArgumentException
     */
    public static List<Money> allocate(Money total, List<BigDecimal> weights) {
        Objects.requireNonNull(total, "total");
        Objects.requireNonNull(weights, "weights");
        BigDecimal sumW = BigDecimal.ZERO;
        for (BigDecimal w : weights) {
            Objects.requireNonNull(w, "weight");
            if (w.signum() < 0) {
                throw new IllegalArgumentException("weight must not be negative: " + w);
            }
            sumW = sumW.add(w);
        }
        if (sumW.signum() == 0) {
            throw new IllegalArgumentException("weights all zero");
        }
        BigDecimal t = total.amount().abs();
        List<BigDecimal> exact = new ArrayList<>(weights.size());
        List<BigDecimal> cut = new ArrayList<>(weights.size());
        BigDecimal cutSum = BigDecimal.ZERO;
        for (BigDecimal w : weights) {
            BigDecimal x = t.multiply(w).divide(sumW, EXACT_SCALE, RoundingMode.DOWN);
            BigDecimal c = x.setScale(2, RoundingMode.DOWN);
            exact.add(x);
            cut.add(c);
            cutSum = cutSum.add(c);
        }
        // 向下取整丢掉的分数，至多 weights.size() 个（每行丢不到 1 分，精确值本身也向下截断）
        int cents = t.subtract(cutSum).movePointRight(2).intValueExact();
        List<Integer> order = IntStream.range(0, weights.size())
                .boxed()
                .sorted(Comparator.comparing((Integer i) -> exact.get(i).subtract(cut.get(i)))
                        .reversed()
                        .thenComparing(i -> i))
                .toList();
        for (int k = 0; k < cents; k++) {
            int i = order.get(k);
            cut.set(i, cut.get(i).add(CENT));
        }
        boolean negative = total.isNegative();
        return cut.stream()
                .map(v -> new Money(negative ? v.negate() : v, total.currency()))
                .toList();
    }
}
