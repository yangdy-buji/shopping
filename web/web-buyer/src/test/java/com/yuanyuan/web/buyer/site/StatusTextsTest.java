package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.api.AftersaleAction;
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
    void timelineLabelsAreChineseOnTheChinaSite() {
        assertThat(StatusTexts.timeline(true, "Ordered")).isEqualTo("下单");
        assertThat(StatusTexts.timeline(true, "Cancellation requested")).isEqualTo("申请取消");
        assertThat(StatusTexts.timeline(false, "Ordered")).isEqualTo("Ordered");
        assertThat(StatusTexts.timeline(true, "Something new")).isEqualTo("Something new");
        assertThat(StatusTexts.timeline(true, null)).isNull();
    }

    @Test
    void everyBuyerVisibleAftersaleActionHasTextInBothLanguages() {
        for (AftersaleAction a : AftersaleAction.values()) {
            if (a == AftersaleAction.RISK_FLAGGED) {
                continue; // 内部风控标记，不给买家看
            }
            assertThat(StatusTexts.aftersaleAction(true, a.name()))
                    .as("zh %s", a)
                    .isNotBlank();
            assertThat(StatusTexts.aftersaleAction(false, a.name()))
                    .as("en %s", a)
                    .isNotBlank();
        }
        assertThat(StatusTexts.aftersaleAction(true, "RISK_FLAGGED")).isNull();
        assertThat(StatusTexts.aftersaleAction(true, null)).isNull();
    }

    @Test
    void couponStatusesIncludeLockedAndVoided() {
        assertThat(StatusTexts.coupon(true, "LOCKED")).isEqualTo("下单占用中");
        assertThat(StatusTexts.coupon(true, "VOIDED")).isEqualTo("已作废");
        assertThat(StatusTexts.coupon(false, "AVAILABLE")).isEqualTo("Available");
        assertThat(StatusTexts.coupon(false, "OTHER")).isNull();
    }
}
