package com.yuanyuan.agent.domain;

import com.yuanyuan.common.pii.PiiMasker;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * 读工具出口的统一脱敏（平台 SPI 计划 N3 步骤 3；AI 自动化页「组成 → 读工具」：返回前按字段脱敏，姓名、地址、电话、邮箱只给掩码或不给）。
 *
 * <p>各工具的输出 record 本就只含白名单字段，这里是第二道：对序列化后的 JSON 树原地处理，嵌套对象与数组递归。
 *
 * <ul>
 *   <li><b>按字段名删除</b>：姓名、邮箱、电话、地址、完整邮编一类的键（与 {@link PiiGuard} 同一套键集合：name、firstName、lastName、email、phone、
 *       line1、line2、address、street、zip……；以 name 结尾者除商品、品牌、类目、仓库等非人名前缀外一律视为姓名；邮编键的值是 3 位数字时保留）。
 *   <li><b>字符串值掩码</b>：{@link PiiMasker#scrub}（邮箱、Luhn 卡号、美国电话）+ {@link PiiGuard#maskAddresses}（街道地址、PO Box）。
 *       键名以 id / no / number 结尾且值只有数字时不查电话与卡号（雪花 id、订单号、运单号不被误伤）；JSON 数字节点不扫描。
 *   <li><b>已知值替换</b>：调用方给出的已知个人信息（如工单关联订单的收件人姓名、街道）在字符串值里出现即换成 {@code ***}——自由文本里的人名
 *       无法靠规则识别（与 {@code PiiMasker}、{@code PiiGuard} 同一限制），已知的才能替换。
 * </ul>
 */
public final class ToolOutputRedactor {

    public static final String MASK = PiiMasker.REDACTED;
    private static final Pattern DIGITS = Pattern.compile("^[\\d\\s,]+$");

    private ToolOutputRedactor() {}

    /** @param removed 删除的字段数；@param masked 被掩码的字符串值个数 */
    public record Result(int removed, int masked) {
        public int total() {
            return removed + masked;
        }
    }

    public static Result redact(JsonNode root) {
        return redact(root, List.of());
    }

    /** @param knownValues 已知的个人信息原文（长度 ≥ 3 的才替换，避免误伤），不区分大小写 */
    public static Result redact(JsonNode root, List<String> knownValues) {
        List<String> known = new ArrayList<>();
        if (knownValues != null) {
            knownValues.stream()
                    .filter(v -> v != null && v.strip().length() >= 3)
                    .map(String::strip)
                    .sorted((a, b) -> b.length() - a.length())
                    .forEach(known::add);
        }
        int[] counts = new int[2];
        walk(root, null, known, counts);
        return new Result(counts[0], counts[1]);
    }

    private static void walk(JsonNode node, String key, List<String> known, int[] counts) {
        if (node instanceof ObjectNode obj) {
            List<String> drop = new ArrayList<>();
            List<Map.Entry<String, JsonNode>> entries = new ArrayList<>(obj.properties());
            for (Map.Entry<String, JsonNode> e : entries) {
                JsonNode v = e.getValue();
                String valueText = v == null || v.isNull() ? null : (v.isValueNode() ? v.asString() : "x");
                if (valueText != null
                        && !valueText.isBlank()
                        && PiiGuard.kindOfKey(e.getKey(), valueText).isPresent()) {
                    drop.add(e.getKey());
                    continue;
                }
                if (v != null && v.isString()) {
                    String masked = maskText(e.getKey(), v.asString(), known);
                    if (!masked.equals(v.asString())) {
                        obj.put(e.getKey(), masked);
                        counts[1]++;
                    }
                } else if (v != null) {
                    walk(v, e.getKey(), known, counts);
                }
            }
            drop.forEach(obj::remove);
            counts[0] += drop.size();
        } else if (node instanceof ArrayNode arr) {
            for (int i = 0; i < arr.size(); i++) {
                JsonNode v = arr.get(i);
                if (v != null && v.isString()) {
                    String masked = maskText(key, v.asString(), known);
                    if (!masked.equals(v.asString())) {
                        arr.set(i, StringNode.valueOf(masked));
                        counts[1]++;
                    }
                } else if (v != null) {
                    walk(v, key, known, counts);
                }
            }
        }
    }

    /** 自由文本的掩码（工具在组装输出时先用已知值处理买家留言等；出口还会再过一遍）。 */
    public static String maskFreeText(String text, List<String> knownValues) {
        List<String> known = knownValues == null
                ? List.of()
                : knownValues.stream()
                        .filter(v -> v != null && v.strip().length() >= 3)
                        .map(String::strip)
                        .sorted((a, b) -> b.length() - a.length())
                        .toList();
        return maskText(null, text, known);
    }

    /** 单个字符串值的掩码（数组元素沿用所在字段的键名）。 */
    static String maskText(String key, String value, List<String> known) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        String out = value;
        for (String k : known) {
            out = Pattern.compile(Pattern.quote(k), Pattern.CASE_INSENSITIVE)
                    .matcher(out)
                    .replaceAll(MASK);
        }
        boolean internalNumber = key != null
                && PiiGuard.isInternalNumberKey(key)
                && DIGITS.matcher(out).matches();
        if (!internalNumber) {
            out = PiiMasker.scrub(out);
        }
        return PiiGuard.maskAddresses(out);
    }
}
