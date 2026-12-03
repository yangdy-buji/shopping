package com.yuanyuan.channel.logistics.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.logistics.api.LogisticsCapability;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.api.NotificationKind;
import com.yuanyuan.channel.logistics.api.ShipmentDirection;
import com.yuanyuan.channel.logistics.api.StandardTrackStatus;
import com.yuanyuan.channel.logistics.api.VoidStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.ShippingCapability;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.TrackStatus;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 平台侧物流适配的纯函数部分（平台 SPI 计划 M3，platform-spi #874）：平台与契约的五对枚举同值（适配器按名字互转，任一边改名都会在运行时抛异常），
 * 以及 {@code SpiException} → 原错误码的对应表。
 */
class ShippingSpiAdapterTest {

    @Test
    void platformAndContractEnumsHaveTheSameNames() {
        assertThat(names(LogisticsCapability.values())).isEqualTo(names(ShippingCapability.values()));
        assertThat(names(StandardTrackStatus.values())).isEqualTo(names(TrackStatus.values()));
        assertThat(names(VoidStatus.values())).isEqualTo(names(com.yuanyuan.spi.logistics.VoidStatus.values()));
        assertThat(names(NotificationKind.values()))
                .isEqualTo(names(com.yuanyuan.spi.logistics.NotificationKind.values()));
        assertThat(names(ShipmentDirection.values()))
                .isEqualTo(names(com.yuanyuan.spi.logistics.ShipmentDirection.values()));
    }

    @Test
    void translationKeepsTheExistingErrorCodes() {
        BizException open = ShippingSpiAdapter.translate(SpiException.notSent("circuit breaker easypost is open"));
        assertThat(open.code()).isEqualTo(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE.code());
        assertThat(open.getMessage()).isNotEqualTo(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE.defaultMessage());

        BizException rejected = ShippingSpiAdapter.translate(
                SpiException.businessRejected(ShippingReasons.ADDRESS_INVALID, "SHIPMENT.INVALID"));
        assertThat(rejected.code()).isEqualTo(LogisticsError.CHANNEL_LOGISTICS_LABEL_REJECTED.code());
        assertThat(rejected.details())
                .containsEntry("reason", "ADDRESS_INVALID")
                .containsEntry("providerCode", "SHIPMENT.INVALID");
        assertThat(ShippingSpiAdapter.translate(SpiException.businessRejected("NO_RATE", "NO_RATE"))
                        .details())
                .containsEntry("reason", "NO_RATE")
                .doesNotContainKey("providerCode");

        for (SpiException e : new SpiException[] {
            SpiException.retryable("503"),
            SpiException.unknownOutcome("timeout", null),
            SpiException.authFailed("401"),
            SpiException.rateLimited("429", null),
            SpiException.unsupported("labels"),
            SpiException.invalidRequest("x")
        }) {
            BizException b = ShippingSpiAdapter.translate(e);
            assertThat(b.code()).as(e.kind().name()).isEqualTo(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE.code());
            assertThat(b.getCause()).isSameAs(e);
        }
    }

    @Test
    void chinaAddressFieldsReachTheContract() {
        var cn = ShippingSpiAdapter.party(new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress(
                "张三", null, "文三路 1 号", null, "杭州市", "浙江省", "310000", "CN", "13800138000", null, null, "西湖区", "330106"));
        assertThat(cn.address().district()).isEqualTo("西湖区");
        assertThat(cn.address().regionCode()).isEqualTo("330106");
        var us = ShippingSpiAdapter.party(new com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress(
                "A", null, "417 Montgomery St", null, "San Francisco", "CA", "94104", "US", null, null, null));
        assertThat(us.address().district()).isNull();
        assertThat(us.address().regionCode()).isNull();
    }

    @Test
    void nullDraftStaysNull() {
        assertThat(ShippingSpiAdapter.toContract(null)).isNull();
    }

    private static java.util.List<String> names(Enum<?>[] values) {
        return Stream.of(values).map(Enum::name).toList();
    }
}
