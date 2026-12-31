package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 中国站发货期限（cn-#166）：付款后 48 小时，可配置；承诺更早时按承诺。 */
class ChinaShipDeadlineTest {

    static final Instant PAID = Instant.parse("2026-12-26T06:07:00Z");

    @Test
    void capsAtTheConfiguredHoursAfterPayment() {
        Instant twoDays = Instant.parse("2026-12-28T06:07:00Z");
        assertThat(ChinaShipDeadline.cap(Instant.parse("2026-12-29T15:59:59Z"), PAID, 48))
                .isEqualTo(twoDays);
        Instant earlier = Instant.parse("2026-12-27T15:59:59Z");
        assertThat(ChinaShipDeadline.cap(earlier, PAID, 48)).isEqualTo(earlier);
    }

    @Test
    void hoursComeFromConfigWithDefault48() {
        assertThat(ChinaShipDeadline.hours(k -> Optional.empty())).isEqualTo(48);
        assertThat(ChinaShipDeadline.hours(
                        k -> ChinaShipDeadline.HOURS_CONFIG.equals(k) ? Optional.of("24") : Optional.empty()))
                .isEqualTo(24);
    }
}
