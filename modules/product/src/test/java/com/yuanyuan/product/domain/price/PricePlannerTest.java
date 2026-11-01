package com.yuanyuan.product.domain.price;

import static com.yuanyuan.product.domain.price.Lines.T0;
import static com.yuanyuan.product.domain.price.Lines.canceled;
import static com.yuanyuan.product.domain.price.Lines.cost;
import static com.yuanyuan.product.domain.price.Lines.regular;
import static com.yuanyuan.product.domain.price.Lines.sale;
import static com.yuanyuan.product.domain.price.Lines.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.PriceError;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.domain.price.PricePlanner.Plan;
import com.yuanyuan.product.domain.price.PricePlanner.Truncate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class PricePlannerTest {

    static final Instant H1 = T0.plus(Duration.ofHours(1));
    static final Instant H2 = T0.plus(Duration.ofHours(2));
    static final Instant H3 = T0.plus(Duration.ofHours(3));

    static void assertError(Runnable r, PriceError e) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(
                        BizException.class, b -> assertThat(b.code()).isEqualTo(e.code()));
    }

    @Test
    void firstRegularIsActiveNow() {
        Plan p = PricePlanner.plan(PriceType.REGULAR, usd("10.00"), null, null, List.of(), T0);
        assertThat(p.startAt()).isEqualTo(T0);
        assertThat(p.endAt()).isNull();
        assertThat(p.status()).isEqualTo(PriceStatus.ACTIVE);
        assertThat(p.effectiveNow()).isTrue();
        assertThat(p.truncations()).isEmpty();
        assertThat(p.cancellations()).isEmpty();
    }

    @Test
    void immediateRegularTruncatesCurrentOne() {
        var existing = List.of(
                regular(1, "10.00", T0.minus(Duration.ofDays(1)), null),
                regular(2, "9.00", T0.minus(Duration.ofDays(5)), T0.minus(Duration.ofDays(1))),
                canceled(regular(3, "8.00", null, null)),
                sale(4, "5.00", H1, H2));
        Plan p = PricePlanner.plan(PriceType.REGULAR, usd("12.00"), T0.minus(Duration.ofHours(1)), null, existing, T0);
        // 过去的开始时间按 now 处理，不回溯
        assertThat(p.startAt()).isEqualTo(T0);
        assertThat(p.truncations()).containsExactly(new Truncate(1, T0));
        assertThat(p.cancellations()).isEmpty();
    }

    @Test
    void scheduledRegularTruncatesPreviousAndCancelsLaterPlans() {
        var existing = List.of(
                regular(1, "10.00", T0.minus(Duration.ofDays(1)), null),
                new PriceLine(2, PriceType.REGULAR, usd("11.00"), H3, null, PriceStatus.SCHEDULED, null));
        Plan p = PricePlanner.plan(PriceType.REGULAR, usd("12.00"), H2, null, existing, T0);
        assertThat(p.status()).isEqualTo(PriceStatus.SCHEDULED);
        assertThat(p.effectiveNow()).isFalse();
        assertThat(p.startAt()).isEqualTo(H2);
        assertThat(p.truncations()).containsExactly(new Truncate(1, H2));
        assertThat(p.cancellations()).containsExactly(2L);
    }

    @Test
    void regularMustNotHaveEnd() {
        assertError(
                () -> PricePlanner.plan(PriceType.REGULAR, usd("1.00"), null, H1, List.of(), T0),
                PriceError.PRICE_INVALID_WINDOW);
    }

    @Test
    void amountMustBePositive() {
        assertError(
                () -> PricePlanner.plan(PriceType.REGULAR, usd("0.00"), null, null, List.of(), T0),
                PriceError.PRICE_INVALID_AMOUNT);
        assertError(
                () -> PricePlanner.plan(PriceType.REGULAR, usd("-1.00"), null, null, List.of(), T0),
                PriceError.PRICE_INVALID_AMOUNT);
        assertError(() -> PricePlanner.requirePositive(null), PriceError.PRICE_INVALID_AMOUNT);
    }

    @Test
    void msrpIsNotPlannedHere() {
        assertError(
                () -> PricePlanner.plan(PriceType.MSRP, usd("1.00"), null, null, List.of(), T0),
                PriceError.PRICE_TYPE_NOT_ALLOWED);
    }

    @Test
    void saleNeedsValidWindow() {
        var base = List.of(regular(1, "10.00", null, null));
        assertError(
                () -> PricePlanner.plan(PriceType.SALE, usd("5.00"), null, H1, base, T0),
                PriceError.PRICE_INVALID_WINDOW);
        assertError(
                () -> PricePlanner.plan(PriceType.SALE, usd("5.00"), H1, null, base, T0),
                PriceError.PRICE_INVALID_WINDOW);
        assertError(
                () -> PricePlanner.plan(PriceType.SALE, usd("5.00"), H2, H1, base, T0),
                PriceError.PRICE_INVALID_WINDOW);
        assertError(
                () -> PricePlanner.plan(PriceType.SALE, usd("5.00"), H1, H1, base, T0),
                PriceError.PRICE_INVALID_WINDOW);
        // 已经结束的窗口
        assertError(
                () -> PricePlanner.plan(PriceType.SALE, usd("5.00"), T0.minus(Duration.ofHours(2)), T0, base, T0),
                PriceError.PRICE_INVALID_WINDOW);
    }

    @Test
    void saleNeedsRegular() {
        assertError(
                () -> PricePlanner.plan(PriceType.SALE, usd("5.00"), H1, H2, List.of(), T0),
                PriceError.PRICE_REGULAR_REQUIRED);
        assertError(
                () -> PricePlanner.plan(
                        PriceType.SALE, usd("5.00"), H1, H2, List.of(canceled(regular(1, "1.00", null, null))), T0),
                PriceError.PRICE_REGULAR_REQUIRED);
    }

    @Test
    void overlappingSaleIsRejectedButAdjacentAndCanceledAreFine() {
        var existing =
                List.of(regular(1, "10.00", null, null), sale(2, "5.00", H1, H2), canceled(sale(3, "4.00", H2, H3)));
        assertError(
                () -> PricePlanner.plan(PriceType.SALE, usd("6.00"), T0, H1.plusMillis(1), existing, T0),
                PriceError.PRICE_SALE_OVERLAP);
        Plan adjacent = PricePlanner.plan(PriceType.SALE, usd("6.00"), H2, H3, existing, T0);
        assertThat(adjacent.status()).isEqualTo(PriceStatus.SCHEDULED);
        assertThat(adjacent.startAt()).isEqualTo(H2);
        assertThat(adjacent.endAt()).isEqualTo(H3);
        Plan before = PricePlanner.plan(PriceType.SALE, usd("6.00"), T0.minus(Duration.ofHours(1)), H1, existing, T0);
        // 开始时间已过去按 now 处理，立即生效
        assertThat(before.startAt()).isEqualTo(T0);
        assertThat(before.status()).isEqualTo(PriceStatus.ACTIVE);
    }

    @Test
    void costReplacesPreviousCost() {
        var existing = List.of(
                cost(1, "5.00", T0.minus(Duration.ofDays(3)), null),
                cost(2, "4.00", T0.minus(Duration.ofDays(9)), T0.minus(Duration.ofDays(3))),
                canceled(cost(3, "3.00", null, null)),
                regular(4, "10.00", null, null));
        Plan p = PricePlanner.plan(PriceType.COST, usd("6.00"), H1, null, existing, T0);
        assertThat(p.startAt()).isEqualTo(T0);
        assertThat(p.status()).isEqualTo(PriceStatus.ACTIVE);
        assertThat(p.truncations()).containsExactly(new Truncate(1, T0));
    }
}
