package com.yuanyuan.pricing.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class AllocatorTest {

    private static List<BigDecimal> w(String... v) {
        return java.util.Arrays.stream(v).map(BigDecimal::new).toList();
    }

    private static Money sum(List<Money> parts) {
        return parts.stream().reduce(Money.zero(), Money::plus);
    }

    @Test
    void designExampleOrderPromotion() {
        // 专题 §4.4：满减 10 按 80 : 30 分摊，精确值 7.2727 / 2.7273，尾差给小数部分更大的 B
        assertThat(Allocator.allocate(Money.usd("10.00"), w("80.00", "30.00")))
                .containsExactly(Money.usd("7.27"), Money.usd("2.73"));
    }

    @Test
    void designExampleCoupon() {
        // 券 5 按 72.73 : 27.27 分摊：3.6365 / 1.3635，0.01 给 A
        assertThat(Allocator.allocate(Money.usd("5.00"), w("72.73", "27.27")))
                .containsExactly(Money.usd("3.64"), Money.usd("1.36"));
    }

    @Test
    void tieGoesToEarlierLine() {
        assertThat(Allocator.allocate(Money.usd("0.01"), w("1", "1", "1")))
                .containsExactly(Money.usd("0.01"), Money.usd("0.00"), Money.usd("0.00"));
        assertThat(Allocator.allocate(Money.usd("0.02"), w("1", "1", "1")))
                .containsExactly(Money.usd("0.01"), Money.usd("0.01"), Money.usd("0.00"));
    }

    @Test
    void negativeTotalKeepsSign() {
        assertThat(Allocator.allocate(Money.usd("-10.00"), w("80", "30")))
                .containsExactly(Money.usd("-7.27"), Money.usd("-2.73"));
    }

    @Test
    void zeroTotalAndZeroWeightLines() {
        assertThat(Allocator.allocate(Money.zero(), w("3", "0", "5")))
                .containsExactly(Money.zero(), Money.zero(), Money.zero());
        assertThat(Allocator.allocate(Money.usd("1.00"), w("0", "1", "0")))
                .containsExactly(Money.zero(), Money.usd("1.00"), Money.zero());
    }

    @Test
    void rejectsInvalidWeights() {
        assertThatThrownBy(() -> Allocator.allocate(Money.usd("1"), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Allocator.allocate(Money.usd("1"), w("0", "0")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Allocator.allocate(Money.usd("1"), w("1", "-1")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void extremeLineCount() {
        // 1000 行各 1 分权重，分 0.07：前 7 行各 0.01
        List<BigDecimal> weights = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            weights.add(BigDecimal.ONE);
        }
        List<Money> parts = Allocator.allocate(Money.usd("0.07"), weights);
        assertThat(sum(parts)).isEqualTo(Money.usd("0.07"));
        assertThat(parts.subList(0, 7)).allMatch(m -> m.equals(Money.usd("0.01")));
        assertThat(parts.subList(7, 1000)).allMatch(Money::isZero);
        // 大额：DECIMAL(18,2) 上限附近
        List<Money> big = Allocator.allocate(Money.usd("9999999999999999.99"), w("1", "2", "3"));
        assertThat(sum(big)).isEqualTo(Money.usd("9999999999999999.99"));
    }

    /** 性质测试：随机权重与总额下，合计恒等、同号、尾差落点确定（重复计算结果相同），且不超过可承受金额。 */
    @Test
    void propertiesHoldForRandomInputs() {
        Random random = new Random(20261117L);
        for (int round = 0; round < 3000; round++) {
            int n = 1 + random.nextInt(round % 50 == 0 ? 400 : 12);
            List<BigDecimal> weights = new ArrayList<>(n);
            BigDecimal sumW = BigDecimal.ZERO;
            for (int i = 0; i < n; i++) {
                BigDecimal wt =
                        random.nextInt(5) == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(random.nextInt(100_000), 2);
                weights.add(wt);
                sumW = sumW.add(wt);
            }
            if (sumW.signum() == 0) {
                weights.set(0, new BigDecimal("0.01"));
                sumW = new BigDecimal("0.01");
            }
            // 总额不超过权重之和（优惠不超过可承受金额的场景）
            long maxCents = sumW.movePointRight(2).longValueExact();
            long cents = (long) (random.nextDouble() * (maxCents + 1));
            boolean negative = random.nextBoolean();
            Money total = Money.usd(BigDecimal.valueOf(negative ? -cents : cents, 2));

            List<Money> parts = Allocator.allocate(total, weights);
            assertThat(parts).hasSize(n);
            assertThat(sum(parts)).isEqualTo(total);
            assertThat(Allocator.allocate(total, weights)).isEqualTo(parts);
            for (int i = 0; i < n; i++) {
                Money p = parts.get(i);
                if (weights.get(i).signum() == 0) {
                    assertThat(p.isZero()).isTrue();
                }
                assertThat(negative ? p.isPositive() : p.isNegative()).isFalse();
                assertThat(p.amount().abs()).isLessThanOrEqualTo(weights.get(i));
            }
        }
    }
}
