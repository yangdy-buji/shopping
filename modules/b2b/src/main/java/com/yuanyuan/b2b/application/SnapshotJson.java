package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.domain.SnapshotModel;
import com.yuanyuan.common.crypto.Hashes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 快照 JSON 与内容哈希。哈希按站点契约的规范化 JSON 算（contract/README.md）：对象键按 Unicode 码点排序、无空白、
 * 字符串转义与 ECMAScript JSON.stringify 一致；不用 Jackson 的输出（键按 UTF-16 码元比较、控制字符转成大写十六进制，都对不上）。
 */
final class SnapshotJson {

    /** 字段顺序 = record 声明顺序；null 照写（moqQty）。 */
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private static final Comparator<String> BY_CODE_POINT = SnapshotJson::compareCodePoints;

    private SnapshotJson() {}

    static String write(SnapshotModel m) {
        return JSON.writeValueAsString(m);
    }

    static JsonNode tree(SnapshotModel m) {
        return JSON.valueToTree(m);
    }

    /** 不是 JSON 抛 JacksonException。 */
    static JsonNode parse(String json) {
        return JSON.readTree(json);
    }

    static SnapshotModel model(JsonNode tree) {
        return JSON.treeToValue(tree, SnapshotModel.class);
    }

    static String writeNode(JsonNode node) {
        return JSON.writeValueAsString(node);
    }

    static ObjectNode object() {
        return JSON.createObjectNode();
    }

    /** 去掉 catalogVersion、generatedAt 后的规范化 JSON 的 SHA-256。 */
    static String contentSha256(JsonNode snapshot) {
        ObjectNode copy = ((ObjectNode) snapshot).deepCopy();
        copy.remove(List.of("catalogVersion", "generatedAt"));
        return Hashes.sha256Hex(canonical(copy));
    }

    static String canonical(JsonNode node) {
        StringBuilder out = new StringBuilder();
        write(out, node);
        return out.toString();
    }

    private static void write(StringBuilder out, JsonNode n) {
        switch (n.getNodeType()) {
            case OBJECT -> {
                List<String> keys = new ArrayList<>(n.propertyNames());
                keys.sort(BY_CODE_POINT);
                out.append('{');
                String sep = "";
                for (String k : keys) {
                    out.append(sep);
                    string(out, k);
                    out.append(':');
                    write(out, n.get(k));
                    sep = ",";
                }
                out.append('}');
            }
            case ARRAY -> {
                out.append('[');
                String sep = "";
                for (JsonNode x : n) {
                    out.append(sep);
                    write(out, x);
                    sep = ",";
                }
                out.append(']');
            }
            case STRING -> string(out, n.asString());
            case NUMBER -> {
                if (!n.isIntegralNumber()) {
                    throw new IllegalArgumentException("only integers are allowed in a snapshot");
                }
                out.append(n.bigIntegerValue());
            }
            case BOOLEAN -> out.append(n.booleanValue());
            case NULL -> out.append("null");
            default -> throw new IllegalArgumentException("unsupported JSON node " + n.getNodeType());
        }
    }

    private static void string(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || loneSurrogate(s, i)) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static boolean loneSurrogate(String s, int i) {
        char c = s.charAt(i);
        if (Character.isHighSurrogate(c)) {
            return i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1));
        }
        return Character.isLowSurrogate(c) && (i == 0 || !Character.isHighSurrogate(s.charAt(i - 1)));
    }

    private static int compareCodePoints(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) {
                return Integer.compare(x, y);
            }
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }
}
