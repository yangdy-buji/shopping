package com.yuanyuan.inventory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 移动加权成本（变更 iteration-4 #403、#406）。 */
class MovingAverageCostTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void reweightsByOnHandAndReceivedQuantity() {
        // 10 件 @5.00 + 10 件 @7.00 → 6.00
        MovingAverageCost.Receipt r = MovingAverageCost.receive(d("10"), d("5.0000"), d("10"), d("7.00"));
        assertThat(r.newAverage()).isEqualByComparingTo("6.0000");
        assertThat(r.adoptedQuantity()).isZero();
        // 4 位小数四舍五入：3 件 @1.00 + 0 → 不变；2 件 @1 + 1 件 @2 = 1.3333
        assertThat(MovingAverageCost.receive(d("2"), d("1"), d("1"), d("2")).newAverage())
                .isEqualByComparingTo("1.3333");
    }

    @Test
    void firstPriceAdoptsUncostedOnHand() {
        MovingAverageCost.Receipt r = MovingAverageCost.receive(d("3"), null, d("2"), d("4.5"));
        assertThat(r.newAverage()).isEqualByComparingTo("4.5000");
        assertThat(r.adoptedQuantity()).isEqualByComparingTo("3");
        assertThat(MovingAverageCost.receive(BigDecimal.ZERO, null, d("2"), d("4.5"))
                        .adoptedQuantity())
                .isZero();
    }

    @Test
    void nothingOnHandAndNothingReceivedKeepsTheAverage() {
        assertThat(MovingAverageCost.receive(BigDecimal.ZERO, d("8.0000"), BigDecimal.ZERO, d("1"))
                        .newAverage())
                .isEqualByComparingTo("8.0000");
        // 期初只定价（数量 0）而已有成本：均价不变
        assertThat(MovingAverageCost.receive(d("5"), d("8.0000"), BigDecimal.ZERO, d("1"))
                        .newAverage())
                .isEqualByComparingTo("8.0000");
    }
}
