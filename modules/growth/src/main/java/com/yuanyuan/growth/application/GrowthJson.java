package com.yuanyuan.growth.application;

import com.yuanyuan.growth.api.PostAdminApi.CheckIssue;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** grw_* 表 JSON 列的读写（id 列表、字符串列表、检查问题）。读不懂的按空处理。 */
final class GrowthJson {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private GrowthJson() {}

    static String write(Object v) {
        return v == null ? null : JSON.writeValueAsString(v);
    }

    static List<Long> longs(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(JSON.readValue(json, new TypeReference<List<Long>>() {}));
        } catch (RuntimeException e) {
            return new ArrayList<>();
        }
    }

    static List<String> strings(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(JSON.readValue(json, new TypeReference<List<String>>() {}));
        } catch (RuntimeException e) {
            return new ArrayList<>();
        }
    }

    static List<CheckIssue> issues(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return JSON.readValue(json, new TypeReference<List<CheckIssue>>() {});
        } catch (RuntimeException e) {
            return List.of();
        }
    }
}
