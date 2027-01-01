package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 即时配送按两点直线距离分档（cn-#170）；门店筛选与原因见中国站集成测试。 */
class InstantStoresTest {

    private static int meters(String lng1, String lat1, String lng2, String lat2) {
        return InstantStores.meters(
                new BigDecimal(lng1), new BigDecimal(lat1), new BigDecimal(lng2), new BigDecimal(lat2));
    }

    @Test
    void straightLineDistance() {
        assertThat(meters("119.978", "30.247", "119.978", "30.247")).isZero();
        // 纬度 0.01 度约 1112 米；同样的经度差在北纬 30 度约 961 米
        assertThat(meters("119.978", "30.247", "119.978", "30.257")).isBetween(1110, 1114);
        assertThat(meters("119.978", "30.247", "119.988", "30.247")).isBetween(958, 964);
    }
}
