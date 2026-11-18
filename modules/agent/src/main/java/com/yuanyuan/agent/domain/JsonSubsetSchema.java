package com.yuanyuan.agent.domain;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * 结构化输出的校验（AI 自动化页「护栏 → 双重校验」：AI 的每个输出都有结构化契约）。平台 classpath 不加第三方 JSON Schema 库，这里实现
 * 结构化输出常用的子集：{@code type}（object / array / string / integer / number / boolean / null，或其数组）、{@code properties}、
 * {@code required}、{@code additionalProperties: false}、{@code items}、{@code enum}。其他关键字忽略（提供方的结构化输出已在服务端约束，这里是兜底）。
 */
public final class JsonSubsetSchema {

    private JsonSubsetSchema() {}

    /** 校验，返回违规说明（只有 JSON 路径与关键字，不含值）；空列表为合法。 */
    public static List<String> validate(JsonNode schema, JsonNode value) {
        List<String> errors = new ArrayList<>();
        check(schema, value, "$", errors);
        return errors;
    }

    private static void check(JsonNode schema, JsonNode value, String path, List<String> errors) {
        if (schema == null || !schema.isObject()) {
            return;
        }
        JsonNode type = schema.get("type");
        if (type != null && !typeMatches(type, value)) {
            errors.add(path + ": type");
            return;
        }
        JsonNode en = schema.get("enum");
        if (en != null && en.isArray()) {
            boolean found = false;
            for (JsonNode option : en) {
                if (option.equals(value)) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                errors.add(path + ": enum");
            }
        }
        if (value.isObject()) {
            JsonNode props = schema.get("properties");
            JsonNode required = schema.get("required");
            if (required != null && required.isArray()) {
                for (JsonNode r : required) {
                    if (!value.has(r.asString())) {
                        errors.add(path + "." + r.asString() + ": required");
                    }
                }
            }
            JsonNode additional = schema.get("additionalProperties");
            for (Iterator<Map.Entry<String, JsonNode>> it = value.properties().iterator(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                JsonNode sub = props == null ? null : props.get(e.getKey());
                if (sub != null) {
                    check(sub, e.getValue(), path + "." + e.getKey(), errors);
                } else if (additional != null && additional.isBoolean() && !additional.asBoolean()) {
                    errors.add(path + "." + e.getKey() + ": additionalProperties");
                } else if (additional != null && additional.isObject()) {
                    check(additional, e.getValue(), path + "." + e.getKey(), errors);
                }
            }
        }
        if (value.isArray()) {
            JsonNode items = schema.get("items");
            int i = 0;
            for (JsonNode element : value) {
                check(items, element, path + "[" + i++ + "]", errors);
            }
        }
    }

    private static boolean typeMatches(JsonNode type, JsonNode value) {
        if (type.isArray()) {
            for (JsonNode t : type) {
                if (typeMatches(t, value)) {
                    return true;
                }
            }
            return false;
        }
        return switch (type.asString()) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isString();
            case "integer" ->
                value.isIntegralNumber()
                        || (value.isNumber()
                                && value.decimalValue().stripTrailingZeros().scale() <= 0);
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "null" -> value.isNull();
            default -> true;
        };
    }
}
