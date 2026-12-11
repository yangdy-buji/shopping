package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.OpportunityAdminApi.StaffRef;
import com.yuanyuan.b2b.api.OpportunityStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.type.TypeReference;

/** 商机各类共用的格式转换：时间、员工引用、状态、JSON 元数据。 */
final class OpportunityFormat {

    private static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {};

    private OpportunityFormat() {}

    static Map<String, String> strings(String json) {
        return json == null || json.isBlank() ? Map.of() : B2bJson.JSON.readValue(json, STRINGS);
    }

    static StaffRef ref(Long id, Map<Long, String> names) {
        return id == null ? null : new StaffRef(id, names.getOrDefault(id, String.valueOf(id)));
    }

    static OpportunityStatus status(String s) {
        return s == null ? null : OpportunityStatus.valueOf(s);
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    static String meta(Map<String, String> m) {
        return B2bJson.JSON.writeValueAsString(new TreeMap<>(m));
    }

    /** 当前 UTC 时间，截到毫秒（与库里 DATETIME(3) 一致）。 */
    static LocalDateTime now(Clock clock) {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    }
}
