package com.yuanyuan.agent.domain;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 把读工具的输出压成给模型看的事实（平台 SPI 计划 AI1 步骤 4）。读工具出口已脱敏；这里再去掉模型用不到、又容易被个人信息守卫误判的内容：
 * 内部数字 id（键以 Id / Ids 结尾，雪花 id 可能恰好通过卡号校验）、空值与空数组、{@code tainted} 标记。超过上限截断（截断处标「…」）。
 */
public final class PromptFacts {

    public static final int MAX_CHARS = 6000;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private PromptFacts() {}

    public static String compact(String toolJson) {
        if (toolJson == null || toolJson.isBlank()) {
            return "none";
        }
        JsonNode node;
        try {
            node = JSON.readTree(toolJson);
        } catch (JacksonException e) {
            return "none";
        }
        strip(node);
        String out = JSON.writeValueAsString(node);
        return out.length() <= MAX_CHARS ? out : out.substring(0, MAX_CHARS) + "…";
    }

    private static void strip(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            List<String> drop = new ArrayList<>();
            for (Iterator<Map.Entry<String, JsonNode>> it = obj.properties().iterator(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                String k = e.getKey();
                JsonNode v = e.getValue();
                boolean idKey =
                        (k.endsWith("Id") || k.endsWith("Ids") || k.equals("id")) && (v.isNumber() || v.isArray());
                if (idKey
                        || k.equals("tainted")
                        || v.isNull()
                        || (v.isArray() && v.isEmpty())
                        || (v.isString() && v.asString().isBlank())) {
                    drop.add(k);
                } else {
                    strip(v);
                }
            }
            drop.forEach(obj::remove);
        } else if (node != null && node.isArray()) {
            for (JsonNode child : node) {
                strip(child);
            }
        }
    }
}
