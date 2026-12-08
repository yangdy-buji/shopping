package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.api.AftersaleStatus;
import org.junit.jupiter.api.Test;

class StatusTextsTest {

    @Test
    void everyAftersaleStatusHasTextInBothLanguages() {
        for (AftersaleStatus s : AftersaleStatus.values()) {
            assertThat(StatusTexts.aftersale(true, s.name())).as("zh %s", s).isNotBlank();
            assertThat(StatusTexts.aftersale(false, s.name())).as("en %s", s).isNotBlank();
        }
        assertThat(StatusTexts.aftersale(true, "REFUNDED")).isEqualTo("已退款");
        assertThat(StatusTexts.aftersale(false, "REFUNDED")).isEqualTo("Refunded");
        assertThat(StatusTexts.aftersale(true, "NOPE")).isNull();
        assertThat(StatusTexts.aftersale(true, null)).isNull();
    }

    @Test
    void couponStatusesIncludeLockedAndVoided() {
        assertThat(StatusTexts.coupon(true, "LOCKED")).isEqualTo("下单占用中");
        assertThat(StatusTexts.coupon(true, "VOIDED")).isEqualTo("已作废");
        assertThat(StatusTexts.coupon(false, "AVAILABLE")).isEqualTo("Available");
        assertThat(StatusTexts.coupon(false, "OTHER")).isNull();
    }
}
