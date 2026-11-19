package com.yuanyuan.spi.analytics;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 一条标准分析事件。
 *
 * @param eventId 平台生成的 UUID（提供方据此去重：同一事件重发不重复计数）
 * @param name 事件名（平台白名单里的名字，或 {@link #IDENTIFY}）
 * @param distinctId 访客或用户的标识（{@code u_<用户 id>} 或匿名访客 id），不含个人信息
 * @param occurredAt 发生时间
 * @param properties 属性（平台已按白名单清洗；值只有数字、布尔、枚举、内部 id 与州码，序列化为 JSON 时数字与布尔按原类型）
 */
public record AnalyticsEvent(
        String eventId, String name, String distinctId, Instant occurredAt, Map<String, Object> properties) {

    /**
     * 匿名 id 与用户 id 的关联事件：{@code distinctId} 为用户标识，属性 {@link #ANON_DISTINCT_ID} 为之前的匿名 id
     * （提供方声明 {@link AnalyticsCapability#IDENTIFY} 才会收到）。
     */
    public static final String IDENTIFY = "$identify";

    /** {@link #IDENTIFY} 事件里的匿名 id 属性名。 */
    public static final String ANON_DISTINCT_ID = "$anon_distinct_id";

    private static final Pattern NAME = Pattern.compile("^\\$?[a-z][a-z0-9_]{0,63}$");
    private static final Pattern DISTINCT = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    public AnalyticsEvent {
        Objects.requireNonNull(eventId, "eventId");
        UUID.fromString(eventId);
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid event name");
        }
        if (distinctId == null || !DISTINCT.matcher(distinctId).matches()) {
            throw new IllegalArgumentException("invalid distinct id");
        }
        Objects.requireNonNull(occurredAt, "occurredAt");
        Map<String, Object> copy = new LinkedHashMap<>();
        if (properties != null) {
            properties.forEach((k, v) -> {
                if (k != null && v != null) {
                    if (!(v instanceof String || v instanceof Number || v instanceof Boolean)) {
                        throw new IllegalArgumentException("property " + k + " must be a string, number or boolean");
                    }
                    copy.put(k, v);
                }
            });
        }
        properties = java.util.Collections.unmodifiableMap(copy);
    }

    /** 只输出事件名、id 与属性键，不输出属性值与访客标识。 */
    @Override
    public String toString() {
        return "AnalyticsEvent[" + name + " " + eventId + " keys=" + properties.keySet() + "]";
    }
}
