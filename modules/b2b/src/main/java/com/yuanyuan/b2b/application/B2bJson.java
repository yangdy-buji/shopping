package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import tools.jackson.databind.json.JsonMapper;

/** b2b_* 表双语 JSON 列的读写。 */
final class B2bJson {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private B2bJson() {}

    static String write(Bilingual v) {
        return v == null ? null : JSON.writeValueAsString(v);
    }

    static Bilingual read(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        return JSON.readValue(json, Bilingual.class);
    }
}
