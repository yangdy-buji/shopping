package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.DeliveryTimeQuery;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.DeliveryTimeView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.EstimateWarehouse;
import com.yuanyuan.fulfillment.application.CarrierDeliveryTimes.Window;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressMapper;
import com.yuanyuan.fulfillment.infrastructure.ShipFromAddressRow;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.user.api.GeoRegionApi;
import com.yuanyuan.user.api.GeoRegionApi.RegionPath;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 当前物流提供方给的预计送达（cn-#126）：只问当前提供方、缓存、以及各种情况下回退（返回空）。 */
class CarrierDeliveryTimesTest {

    private static final LocalDate SHIP_BY = LocalDate.of(2026, 12, 28);

    private final ChannelLogisticsApi channel = mock(ChannelLogisticsApi.class);
    private final GeoRegionApi regions = mock(GeoRegionApi.class);
    private final ShipFromAddressMapper shipFrom = mock(ShipFromAddressMapper.class);
    private final WarehouseAdminApi warehouses = mock(WarehouseAdminApi.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final Map<String, String> cache = new HashMap<>();
    private final Map<String, Duration> ttls = new HashMap<>();
    private final Map<String, String> config = new HashMap<>();
    private final CarrierDeliveryTimes times = new CarrierDeliveryTimes(
            channel, key -> Optional.ofNullable(config.get(key)), regions, shipFrom, warehouses, redis);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(channel.siteProvider()).thenReturn("sf");
        when(channel.estimatesDeliveryTime("sf")).thenReturn(true);
        region("330106", "浙江省", "杭州市");
        region("330000", "浙江省", "浙江省");
        region("310000", "上海市", "上海市");
        region("310101", "上海市", "上海市");
        region("110000", "北京市", "北京市");
        ShipFromAddressRow from = new ShipFromAddressRow();
        from.regionCode = "330106";
        when(shipFrom.selectOne(any())).thenReturn(from);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenAnswer(i -> cache.get(i.<String>getArgument(0)));
        doAnswer(i -> {
                    cache.put(i.getArgument(0), i.getArgument(1));
                    ttls.put(i.getArgument(0), i.getArgument(2));
                    return null;
                })
                .when(ops)
                .set(anyString(), anyString(), any(Duration.class));
        answer("2026-12-29T04:00:00Z", "2026-12-29T04:00:00Z");
    }

    private void region(String code, String province, String city) {
        when(regions.path(code)).thenReturn(Optional.of(new RegionPath(code, province, city, null, true, true)));
    }

    private void answer(String earliest, String latest) {
        when(channel.estimateDeliveryTime(eq("sf"), any()))
                .thenReturn(Optional.of(new DeliveryTimeView("SF", Instant.parse(earliest), Instant.parse(latest))));
    }

    private static EstimateWarehouse warehouse(long id, boolean carrier, String lb) {
        return new EstimateWarehouse(
                id, "311100", "Asia/Shanghai", LocalTime.of(16, 0), 1, carrier, lb == null ? null : new BigDecimal(lb));
    }

    private Optional<Window> find(String region) {
        return times.lookup(region).find(warehouse(1, true, "2"), SHIP_BY);
    }

    @Test
    void asksTheCurrentProviderOnceAndCachesTheDay() {
        assertThat(find("310101").orElseThrow().carrierCode()).isEqualTo("SF");
        assertThat(find("310000")).isPresent();
        ArgumentCaptor<DeliveryTimeQuery> q = ArgumentCaptor.forClass(DeliveryTimeQuery.class);
        verify(channel, times(1)).estimateDeliveryTime(eq("sf"), q.capture());
        assertThat(q.getValue().fromProvince()).isEqualTo("浙江省");
        assertThat(q.getValue().fromCity()).isEqualTo("杭州市");
        assertThat(q.getValue().toCity()).isEqualTo("上海市");
        // 发货日 18:00（北京时间）揽收
        assertThat(q.getValue().pickupAt()).isEqualTo(Instant.parse("2026-12-28T10:00:00Z"));
        assertThat(ttls.values()).containsExactly(Duration.ofHours(12));
    }

    @Test
    void aProviderWithoutTheCapabilityIsNeverAskedAndNoOtherProviderIsTried() {
        when(channel.siteProvider()).thenReturn("kdniao");
        assertThat(find("310101")).isEmpty();
        verify(channel, never()).estimateDeliveryTime(any(), any());
        verify(regions, never()).path(any());
    }

    @Test
    void provinceOnlyUnknownRegionAndOtherWarehousesFallBack() {
        assertThat(find("330000")).isEmpty();
        assertThat(find("999999")).isEmpty();
        assertThat(find(null)).isEmpty();
        assertThat(times.lookup("310101").find(warehouse(1, false, "2"), SHIP_BY))
                .isEmpty();
        verify(channel, never()).estimateDeliveryTime(any(), any());
    }

    @Test
    void aFailureIsRememberedBrieflyAndStopsFurtherCallsInTheSameRequest() {
        when(channel.estimateDeliveryTime(eq("sf"), any())).thenThrow(new IllegalStateException("timeout"));
        CarrierDeliveryTimes.Lookup lookup = times.lookup("310101");
        assertThat(lookup.find(warehouse(1, true, "2"), SHIP_BY)).isEmpty();
        assertThat(lookup.find(warehouse(2, true, "60"), SHIP_BY)).isEmpty();
        assertThat(find("310101")).isEmpty();
        verify(channel, times(1)).estimateDeliveryTime(any(), any());
        assertThat(ttls.values()).containsExactly(Duration.ofMinutes(2));
    }

    @Test
    void noResultAndImplausibleDatesFallBackAndAreCachedBriefly() {
        when(channel.estimateDeliveryTime(eq("sf"), any())).thenReturn(Optional.empty());
        assertThat(find("310101")).isEmpty();
        answer("2020-10-01T14:00:00Z", "2020-10-01T14:00:00Z");
        assertThat(find("110000")).isEmpty();
        answer("2027-02-20T04:00:00Z", "2027-02-20T04:00:00Z");
        assertThat(times.lookup("310101").find(warehouse(1, true, "60"), SHIP_BY))
                .isEmpty();
        assertThat(ttls).hasSize(3).allSatisfy((k, v) -> assertThat(v).isEqualTo(Duration.ofMinutes(2)));
    }

    @Test
    void withoutRedisTheCarrierIsNotCalled() {
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("down"));
        assertThat(find("310101")).isEmpty();
        verify(channel, never()).estimateDeliveryTime(any(), any());
    }

    @Test
    void thresholdsComeFromConfigAndBadValuesUseTheDefaults() {
        config.put(CarrierDeliveryTimes.PICKUP_TIME, "09:30");
        config.put(CarrierDeliveryTimes.CACHE_TTL, "PT1H");
        assertThat(find("310101")).isPresent();
        assertThat(ttls.values()).containsExactly(Duration.ofHours(1));
        config.put(CarrierDeliveryTimes.PICKUP_TIME, "x");
        assertThat(find("310101")).isPresent();
        ArgumentCaptor<DeliveryTimeQuery> q = ArgumentCaptor.forClass(DeliveryTimeQuery.class);
        verify(channel, times(2)).estimateDeliveryTime(eq("sf"), q.capture());
        assertThat(q.getAllValues().stream().map(DeliveryTimeQuery::pickupAt))
                .containsExactly(Instant.parse("2026-12-28T01:30:00Z"), Instant.parse("2026-12-28T10:00:00Z"));
    }

    @Test
    void weightIsRoundedUpToAStep() {
        assertThat(CarrierDeliveryTimes.weightStep(null)).isEqualTo(1);
        assertThat(CarrierDeliveryTimes.weightStep(new BigDecimal("2.2"))).isEqualTo(1);
        assertThat(CarrierDeliveryTimes.weightStep(new BigDecimal("2.3"))).isEqualTo(3);
        assertThat(CarrierDeliveryTimes.weightStep(new BigDecimal("500"))).isEqualTo(30);
    }
}
