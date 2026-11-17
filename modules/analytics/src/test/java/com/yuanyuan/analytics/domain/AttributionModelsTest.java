package com.yuanyuan.analytics.domain;

import static com.yuanyuan.analytics.domain.AttributionModels.FIRST;
import static com.yuanyuan.analytics.domain.AttributionModels.LAST_NON_DIRECT;
import static com.yuanyuan.analytics.domain.AttributionModels.LINEAR;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.analytics.domain.AttributionModels.Share;
import com.yuanyuan.analytics.domain.AttributionModels.Touch;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class AttributionModelsTest {

    static final Instant PAID = Instant.parse("2026-11-20T18:00:00Z");
    static final Duration WINDOW = Duration.ofDays(30);

    static Touch t(long id, long hoursBeforePaid, boolean direct) {
        return new Touch(id, PAID.minus(Duration.ofHours(hoursBeforePaid)), direct);
    }

    static List<Share> of(List<Share> all, String model) {
        return all.stream().filter(s -> s.model().equals(model)).toList();
    }

    @Test
    void noTouchesGivesOneDirectRowPerModel() {
        List<Share> r = AttributionModels.compute(List.of(), PAID, WINDOW, Money.usd("50.00"));
        assertThat(r).extracting(Share::model).containsExactly(LAST_NON_DIRECT, FIRST, LINEAR);
        assertThat(r).allSatisfy(s -> {
            assertThat(s.touchpointId()).isNull();
            assertThat(s.weight()).isEqualByComparingTo("1");
            assertThat(s.revenue()).isEqualTo(Money.usd("50.00"));
        });
    }

    @Test
    void onlyDirectTouchesLastNonDirectFallsBackToLast() {
        List<Share> r =
                AttributionModels.compute(List.of(t(1, 50, true), t(2, 5, true)), PAID, WINDOW, Money.usd("10.00"));
        assertThat(of(r, LAST_NON_DIRECT))
                .singleElement()
                .extracting(Share::touchpointId)
                .isEqualTo(2L);
        assertThat(of(r, FIRST)).singleElement().extracting(Share::touchpointId).isEqualTo(1L);
    }

    @Test
    void multipleTouchesPickTheRightOnes() {
        // 输入乱序：按时间排序
        List<Touch> touches = List.of(t(3, 1, true), t(1, 100, false), t(2, 10, false));
        List<Share> r = AttributionModels.compute(touches, PAID, WINDOW, Money.usd("99.99"));
        assertThat(of(r, LAST_NON_DIRECT))
                .singleElement()
                .extracting(Share::touchpointId)
                .isEqualTo(2L);
        assertThat(of(r, FIRST)).singleElement().extracting(Share::touchpointId).isEqualTo(1L);
        List<Share> linear = of(r, LINEAR);
        assertThat(linear).extracting(Share::touchpointId).containsExactly(1L, 2L, 3L);
        assertThat(linear.stream().map(Share::weight).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("1");
        // 尾差分配：99.99 / 3 = 33.33、33.33、33.33；权重 0.333333、0.333333、0.333334
        assertThat(linear)
                .extracting(s -> s.revenue().amount().toPlainString())
                .containsExactly("33.33", "33.33", "33.33");
        assertThat(linear)
                .extracting(s -> s.weight().toPlainString())
                .containsExactly("0.333333", "0.333333", "0.333334");
    }

    @Test
    void remainderGoesToTheLastTouch() {
        List<Share> linear = of(
                AttributionModels.compute(
                        List.of(t(1, 3, false), t(2, 2, false), t(3, 1, false)), PAID, WINDOW, Money.usd("10.00")),
                LINEAR);
        assertThat(linear)
                .extracting(s -> s.revenue().amount().toPlainString())
                .containsExactly("3.33", "3.33", "3.34");
        assertThat(linear.stream().map(s -> s.revenue().amount()).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("10.00");
    }

    @Test
    void touchesOutsideTheWindowAreExcluded() {
        List<Touch> touches = List.of(
                t(1, 24 * 31, false), // 窗口外（31 天前）
                t(2, 24 * 30, false), // 恰在窗口起点（含）
                new Touch(3, PAID.plusSeconds(1), false)); // 支付之后
        List<Share> r = AttributionModels.compute(touches, PAID, WINDOW, Money.usd("5.00"));
        assertThat(of(r, FIRST)).singleElement().extracting(Share::touchpointId).isEqualTo(2L);
        assertThat(of(r, LAST_NON_DIRECT))
                .singleElement()
                .extracting(Share::touchpointId)
                .isEqualTo(2L);
        assertThat(of(r, LINEAR)).singleElement().satisfies(s -> {
            assertThat(s.touchpointId()).isEqualTo(2L);
            assertThat(s.weight()).isEqualByComparingTo("1");
        });
    }

    @Test
    void sameInstantOrdersById() {
        Instant at = PAID.minusSeconds(60);
        List<Share> r = AttributionModels.compute(
                List.of(new Touch(9, at, false), new Touch(4, at, false)), PAID, WINDOW, Money.usd("1.00"));
        assertThat(of(r, FIRST)).singleElement().extracting(Share::touchpointId).isEqualTo(4L);
        assertThat(of(r, LAST_NON_DIRECT))
                .singleElement()
                .extracting(Share::touchpointId)
                .isEqualTo(9L);
    }
}
