package com.yuanyuan.trade.infrastructure;

import java.util.List;
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** JSON 列与 Redis 值的序列化（Jackson 3）。金额、数量在快照里以 BigDecimal 字符串保存。 */
public final class TradeJson {

    public static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private TradeJson() {}

    public static String write(Object value) {
        return value == null ? null : MAPPER.writeValueAsString(value);
    }

    public static <T> T read(String json, Class<T> type) {
        return json == null || json.isBlank() ? null : MAPPER.readValue(json, type);
    }

    public static <T> T read(String json, TypeReference<T> type) {
        return json == null || json.isBlank() ? null : MAPPER.readValue(json, type);
    }

    public static List<Long> readLongs(String json) {
        List<Long> v = read(json, new TypeReference<List<Long>>() {});
        return v == null ? List.of() : v;
    }

    public static Map<String, String> readStringMap(String json) {
        Map<String, String> v = read(json, new TypeReference<Map<String, String>>() {});
        return v == null ? Map.of() : v;
    }

    public static Map<String, Map<String, String>> readNestedMap(String json) {
        Map<String, Map<String, String>> v = read(json, new TypeReference<Map<String, Map<String, String>>>() {});
        return v == null ? Map.of() : v;
    }
}
