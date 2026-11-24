package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.ListingContent;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** b2b_* 表双语 JSON 列与展示内容的读写。 */
final class B2bJson {

    /** 多出来的字段忽略：回滚到旧版本应用时要能读新版本写的内容。 */
    static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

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

    static String write(ListingContent v) {
        return v == null ? null : JSON.writeValueAsString(v);
    }

    /** 缺列、缺字段、null 都读成空内容（ListingContent 的归一），不返回 null。 */
    static ListingContent readContent(String json) {
        ListingContent c = json == null || json.isBlank() ? null : JSON.readValue(json, ListingContent.class);
        return c == null ? ListingContent.empty() : c;
    }
}
