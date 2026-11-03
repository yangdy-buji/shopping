package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.report.domain.DailyAggregates.Increment;
import com.yuanyuan.report.domain.DailyAggregates.Line;
import com.yuanyuan.report.domain.DailyAggregates.RefundLine;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DailyAggregatesTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void paidOrderIsSplitByCategoryAndCountedOnceOnThePrimaryCategory() {
        List<Increment> inc = DailyAggregates.forPaid(
                List.of(
                        new Line(7, "GOODS", d("2"), d("10.00")),
                        new Line(8, "GOODS", d("1"), d("30.00")),
                        new Line(7, "GOODS", d("1"), d("5.00")),
                        new Line(8, "GIFT", d("1"), d("12.00"))),
                d("50.00"));
        assertThat(inc).hasSize(2);
        Increment c7 = inc.get(0);
        Increment c8 = inc.get(1);
        assertThat(c7.categoryId()).isEqualTo(7);
        assertThat(c7.gmv()).isEqualByComparingTo("25.00");
        assertThat(c7.units()).isEqualByComparingTo("3");
        assertThat(c7.orders()).isZero();
        assertThat(c7.primary()).isFalse();
        assertThat(c8.primary()).isTrue();
        assertThat(c8.orders()).isEqualTo(1);
        assertThat(c8.gmv()).isEqualByComparingTo("30.00");
        // 50 × 25 / 55 = 22.72（向下取整），尾差归主类目
        assertThat(c7.paidAmount()).isEqualByComparingTo("22.72");
        assertThat(c8.paidAmount()).isEqualByComparingTo("27.28");
        assertThat(c7.paidAmount().add(c8.paidAmount())).isEqualByComparingTo("50.00");
    }

    @Test
    void ordersWithoutGoodsLinesGoToCategoryZero() {
        assertThat(DailyAggregates.forPaid(List.of(new Line(3, "SERVICE", d("1"), d("9.00"))), d("9.00")))
                .singleElement()
                .satisfies(i -> {
                    assertThat(i.categoryId()).isZero();
                    assertThat(i.orders()).isEqualTo(1);
                    assertThat(i.paidAmount()).isEqualByComparingTo("9.00");
                });
        assertThat(DailyAggregates.forPaid(List.of(new Line(3, "GOODS", d("1"), d("0"))), d("0")))
                .singleElement()
                .satisfies(i -> assertThat(i.paidAmount()).isEqualByComparingTo("0"));
    }

    @Test
    void refundRestGoesToTheLargestLine() {
        Map<Long, BigDecimal> r = DailyAggregates.forRefund(
                List.of(new RefundLine(7, d("10.00")), new RefundLine(8, d("20.00"))), d("33.50"));
        assertThat(r.get(7L)).isEqualByComparingTo("10.00");
        assertThat(r.get(8L)).isEqualByComparingTo("23.50");
        assertThat(DailyAggregates.forRefund(List.of(), d("4.00"))).containsEntry(0L, d("4.00"));
        assertThat(DailyAggregates.forRefund(List.of(new RefundLine(7, d("5.00"))), d("5.00")))
                .containsOnlyKeys(7L);
    }
}
