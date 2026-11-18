package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.infrastructure.CarrierMappingMapper;
import com.yuanyuan.channel.logistics.infrastructure.CarrierMappingRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 承运商映射下发（平台 SPI 计划 M3，待定 M3-1 方案 A）：{@code carrier_mapping} 表留在平台，按提供方取出「标准码 → 供应商码」，转成 JSON 放进每次调用的
 * {@code CallContext.settings()["carrier-mapping"]}（{@code ShippingSettings.CARRIER_MAPPING}），包内双向映射。缓存 5 分钟；为空时每次重读
 * （同迁移前 {@code EasyPostLogisticsProvider.loadMappings}）。
 */
@Component
public class CarrierMappingSettings {

    static final Duration TTL = Duration.ofMinutes(5);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private record Cached(String json, boolean empty, Instant loadedAt) {}

    private final CarrierMappingMapper mappings;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public CarrierMappingSettings(CarrierMappingMapper mappings, Clock clock) {
        this.mappings = mappings;
        this.clock = clock;
    }

    /** 该提供方的映射 JSON（键排序，便于包按原文缓存）。 */
    public String json(String provider) {
        Instant now = clock.instant();
        Cached c = cache.get(provider);
        if (c != null && !c.empty() && Duration.between(c.loadedAt(), now).compareTo(TTL) < 0) {
            return c.json();
        }
        Map<String, String> m = new TreeMap<>();
        for (CarrierMappingRow r : mappings.list(provider)) {
            m.put(r.carrierCode, r.providerCarrierCode);
        }
        String json = JSON.writeValueAsString(m);
        cache.put(provider, new Cached(json, m.isEmpty(), now));
        return json;
    }
}
