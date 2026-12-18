package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 履约事件时间早于付款时间时按收到时间记（后台验收 2026-12-18 D7）。 */
class FulfillmentEventTimeTest {

    private static final LocalDateTime PAID = LocalDateTime.parse("2026-12-18T10:00:00");
    private static final Instant RECEIVED = Instant.parse("2026-12-18T12:00:00Z");

    @Test
    void carrierTimeBeforePaymentFallsBackToReceiptTime() {
        assertThat(OrderFulfillmentListener.notBeforePaid(Instant.parse("2026-12-17T08:00:00Z"), RECEIVED, PAID))
                .isEqualTo(RECEIVED);
    }

    @Test
    void carrierTimeAfterPaymentIsKept() {
        Instant reported = Instant.parse("2026-12-18T11:00:00Z");
        assertThat(OrderFulfillmentListener.notBeforePaid(reported, RECEIVED, PAID))
                .isEqualTo(reported);
    }

    @Test
    void missingTimeOrUnknownPaymentKeepsTheOldRule() {
        assertThat(OrderFulfillmentListener.notBeforePaid(null, RECEIVED, PAID)).isEqualTo(RECEIVED);
        Instant reported = Instant.parse("2026-12-01T00:00:00Z");
        assertThat(OrderFulfillmentListener.notBeforePaid(reported, RECEIVED, null))
                .isEqualTo(reported);
    }
}
