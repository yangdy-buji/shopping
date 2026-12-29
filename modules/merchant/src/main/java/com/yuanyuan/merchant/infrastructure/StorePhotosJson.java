package com.yuanyuan.merchant.infrastructure;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 门店照片的库内 JSON：对象 key 数组，按展示顺序。空列读作没有照片。 */
public final class StorePhotosJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private StorePhotosJson() {}

    public static String write(List<String> keys) {
        return JSON.writeValueAsString(keys);
    }

    public static List<String> read(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonNode k : JSON.readTree(json)) {
            out.add(k.asString());
        }
        return out;
    }
}
