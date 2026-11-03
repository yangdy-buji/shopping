package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 发货中心承运商筛选：先转大写再走白名单（review 跟进 D）。 */
class DeliveryCarrierFilterTest {

    @Test
    void lowerCaseInputIsUpperCasedBeforeWhitelist() {
        assertThat(DeliveryQueries.carrierFilter("usps")).isEqualTo("USPS");
        assertThat(DeliveryQueries.carrierFilter(" Fedex_Ground ")).isEqualTo("FEDEX_GROUND");
    }

    @Test
    void charactersOutsideWhitelistAreDropped() {
        assertThat(DeliveryQueries.carrierFilter("ups' OR 1=1 --")).isEqualTo("UPSOR11");
        assertThat(DeliveryQueries.carrierFilter(null)).isEmpty();
    }
}
