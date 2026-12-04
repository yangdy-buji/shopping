package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 轨迹提示的手机号后四位（物流契约 1.2，中国站 C3-3e，cn-#49）：只取数字，不足 4 位为空。中国站取号的整条路径见 CnSiteIntegrationTest。 */
class TrackingPhoneHintTest {

    @Test
    void lastFourDigitsOnly() {
        assertThat(FulfillmentStore.phoneLast4("13900008000")).isEqualTo("8000");
        assertThat(FulfillmentStore.phoneLast4("+86 139-0000-1234")).isEqualTo("1234");
        assertThat(FulfillmentStore.phoneLast4("12a")).isNull();
        assertThat(FulfillmentStore.phoneLast4(null)).isNull();
    }
}
