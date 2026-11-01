package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingDocument.AttrValue;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Specifications 行与类目属性的对应规则（并入属性与 SPECIFICATION_CONFLICT 共用一套）：
 *
 * <ul>
 *   <li>名称匹配：行名与属性编码、属性名都做规范化（小写、去掉括号内容、非字母数字视为空格），再去掉末尾的单位词（capacity_oz →
 *       capacity，“Capacity (cups)” → capacity）；规范化后相等即对应。一行对应多个属性时视为不对应（留在规格表）。
 *   <li>数值属性：取值中第一个数字 + 紧随的单位（可带 Up to / About / Approx. 等前缀）；数字相等且单位与属性单位等价（fl oz = oz、hrs =
 *       hours 等，不做换算）或未写单位即一致。
 *   <li>单选 / 文本：忽略大小写与多余空白后相等；多选：按逗号、分号、斜杠或 and 拆分后集合相等。
 * </ul>
 */
final class SpecificationMatching {

    private SpecificationMatching() {}

    /** 技能包与 spec 中对规则的说明（英文，面向 Agent）。 */
    static final String RULE =
            "Optional. A two-column table (Name | Value). A row whose name matches an attribute fills that"
                    + " attribute when the front matter doesn't set it. Matching: the row name and the attribute code / name are"
                    + " lower-cased, text in parentheses and punctuation are dropped, and a trailing unit word is ignored, so"
                    + " \"Capacity\" matches capacity_oz and capacity_cups, \"Battery life\" matches battery_life_hours. When the"
                    + " front matter also sets the attribute, the row must agree or you get SPECIFICATION_CONFLICT (a warning; the"
                    + " front matter wins): numbers compare the first number in the row and its unit (\"40 fl oz\" = 40 oz,"
                    + " \"Up to 30 hours\" = 30 hours; units are not converted), choices and text compare case-insensitively,"
                    + " lists compare as sets. Rows that match no attribute become the spec table on the product page.";

    private static final Pattern PARENS = Pattern.compile("\\([^)]*\\)");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
    private static final Pattern NUMBER = Pattern.compile("(-?\\d+(?:[.,]\\d+)?)\\s*([A-Za-z\"'][A-Za-z. \"']*)?");
    private static final Pattern LIST_SPLIT = Pattern.compile("\\s*(?:,|;|/|\\band\\b)\\s*", Pattern.CASE_INSENSITIVE);

    /** 单位别名 → 规范单位（只用于判断等价，不做换算）。 */
    private static final Map<String, String> UNITS = Map.ofEntries(
            Map.entry("oz", "oz"),
            Map.entry("ounce", "oz"),
            Map.entry("ounces", "oz"),
            Map.entry("fl oz", "oz"),
            Map.entry("floz", "oz"),
            Map.entry("fluid ounce", "oz"),
            Map.entry("fluid ounces", "oz"),
            Map.entry("h", "hours"),
            Map.entry("hr", "hours"),
            Map.entry("hrs", "hours"),
            Map.entry("hour", "hours"),
            Map.entry("hours", "hours"),
            Map.entry("cup", "cups"),
            Map.entry("cups", "cups"),
            Map.entry("w", "w"),
            Map.entry("watt", "w"),
            Map.entry("watts", "w"),
            Map.entry("lb", "lb"),
            Map.entry("lbs", "lb"),
            Map.entry("pound", "lb"),
            Map.entry("pounds", "lb"),
            Map.entry("in", "in"),
            Map.entry("inch", "in"),
            Map.entry("inches", "in"),
            Map.entry("\"", "in"),
            Map.entry("ft", "ft"),
            Map.entry("foot", "ft"),
            Map.entry("feet", "ft"),
            Map.entry("min", "min"),
            Map.entry("mins", "min"),
            Map.entry("minute", "min"),
            Map.entry("minutes", "min"),
            Map.entry("v", "v"),
            Map.entry("volt", "v"),
            Map.entry("volts", "v"),
            Map.entry("mah", "mah"),
            Map.entry("db", "db"),
            Map.entry("gb", "gb"),
            Map.entry("tb", "tb"),
            Map.entry("ghz", "ghz"),
            Map.entry("mhz", "mhz"),
            Map.entry("btu", "btu"),
            Map.entry("mm", "mm"),
            Map.entry("cm", "cm"),
            Map.entry("qt", "qt"),
            Map.entry("quart", "qt"),
            Map.entry("quarts", "qt"),
            Map.entry("l", "l"),
            Map.entry("liter", "l"),
            Map.entry("liters", "l"),
            Map.entry("ml", "ml"),
            Map.entry("g", "g"),
            Map.entry("kg", "kg"));

    /** 名称规范化：小写、去括号内容、非字母数字视为空格。 */
    static String normalize(String s) {
        String t = PARENS.matcher(s.toLowerCase(Locale.ROOT)).replaceAll(" ");
        return NON_ALNUM.matcher(t).replaceAll(" ").trim();
    }

    /** 去掉末尾的单位词（至少保留一个词）。 */
    static String stripUnit(String normalized) {
        String[] words = normalized.split(" ");
        if (words.length < 2) {
            return normalized;
        }
        String last = words[words.length - 1];
        String lastTwo = words.length >= 3 ? words[words.length - 2] + " " + last : null;
        if (lastTwo != null && UNITS.containsKey(lastTwo)) {
            return String.join(" ", java.util.Arrays.copyOf(words, words.length - 2));
        }
        if (UNITS.containsKey(last)) {
            return String.join(" ", java.util.Arrays.copyOf(words, words.length - 1));
        }
        return normalized;
    }

    static Set<String> keys(String raw) {
        String n = normalize(raw);
        Set<String> out = new HashSet<>();
        if (!n.isEmpty()) {
            out.add(n);
            out.add(stripUnit(n));
        }
        return out;
    }

    /** 行名对应的唯一属性；没有或多于一个时为空。 */
    static Optional<Attribute> match(String rowName, List<Attribute> attributes) {
        Set<String> row = keys(rowName);
        Attribute found = null;
        for (Attribute a : attributes) {
            Set<String> ak = new HashSet<>(keys(a.code()));
            ak.addAll(keys(a.name()));
            if (ak.stream().anyMatch(row::contains)) {
                if (found != null) {
                    return Optional.empty();
                }
                found = a;
            }
        }
        return Optional.ofNullable(found);
    }

    static String canonicalUnit(String unit) {
        if (unit == null) {
            return null;
        }
        String u = unit.toLowerCase(Locale.ROOT)
                .replace(".", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (u.isEmpty()) {
            return null;
        }
        return UNITS.getOrDefault(u, u);
    }

    /** 行取值中的数值与单位（第一个数字）；没有数字为空。 */
    record Measure(BigDecimal number, String unit) {}

    static Optional<Measure> measure(String value) {
        Matcher m = NUMBER.matcher(value);
        if (!m.find()) {
            return Optional.empty();
        }
        BigDecimal n = new BigDecimal(m.group(1).replace(',', '.'));
        String unit = m.group(2) == null ? null : leadingUnit(m.group(2));
        return Optional.of(new Measure(n, unit));
    }

    /** 数字后面的单位：先试两个词（fl oz），再试一个词；不认识的单位原样返回第一个词。 */
    private static String leadingUnit(String tail) {
        String t = tail.toLowerCase(Locale.ROOT).replace(".", " ").trim();
        if (t.startsWith("\"")) {
            return "\"";
        }
        String[] words = t.split("\\s+");
        if (words.length >= 2 && UNITS.containsKey(words[0] + " " + words[1])) {
            return words[0] + " " + words[1];
        }
        return words[0].isEmpty() ? null : words[0];
    }

    static boolean unitCompatible(String rowUnit, String attributeUnit) {
        if (rowUnit == null || attributeUnit == null) {
            return true;
        }
        return canonicalUnit(rowUnit).equals(canonicalUnit(attributeUnit));
    }

    /** 行取值转为属性值；不符合属性类型或可选值时为空。 */
    static Optional<AttrValue> toValue(Attribute a, String value) {
        switch (a.inputType()) {
            case "NUMBER" -> {
                Optional<Measure> m = measure(value);
                if (m.isEmpty() || !unitCompatible(m.get().unit(), a.unit())) {
                    return Optional.empty();
                }
                return Optional.of(new AttrValue(List.of(value.trim()), m.get().number(), null));
            }
            case "MULTI" -> {
                List<String> out = new ArrayList<>();
                for (String part : LIST_SPLIT.split(value.trim())) {
                    Optional<String> v = allowed(a, part);
                    if (part.isBlank()) {
                        continue;
                    }
                    if (v.isEmpty()) {
                        return Optional.empty();
                    }
                    out.add(v.get());
                }
                return out.isEmpty() ? Optional.empty() : Optional.of(new AttrValue(out, null, null));
            }
            case "SINGLE" -> {
                return allowed(a, value.trim()).map(AttrValue::text);
            }
            default -> {
                String v = value.trim();
                return v.isEmpty() || v.length() > 255 ? Optional.empty() : Optional.of(AttrValue.text(v));
            }
        }
    }

    private static Optional<String> allowed(Attribute a, String v) {
        if (a.allowedValues().isEmpty()) {
            return Optional.of(v);
        }
        return a.allowedValues().stream().filter(x -> x.equalsIgnoreCase(v)).findFirst();
    }

    /** 行与头部取值是否一致。 */
    static boolean agrees(Attribute a, AttrValue header, String rowValue) {
        if ("NUMBER".equals(a.inputType()) && header.number() != null) {
            Optional<Measure> m = measure(rowValue);
            if (m.isEmpty() || m.get().number().compareTo(header.number()) != 0) {
                return false;
            }
            String headerUnit = header.unit() != null ? header.unit() : a.unit();
            return unitCompatible(m.get().unit(), headerUnit);
        }
        if ("MULTI".equals(a.inputType())) {
            Set<String> row = new LinkedHashSet<>();
            for (String part : LIST_SPLIT.split(rowValue.trim())) {
                if (!part.isBlank()) {
                    row.add(text(part));
                }
            }
            Set<String> head = new LinkedHashSet<>();
            header.values().forEach(v -> head.add(text(v)));
            return row.equals(head);
        }
        return text(String.join(", ", header.values())).equals(text(rowValue));
    }

    private static String text(String s) {
        return s.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** 头部取值的展示文本（消息里用）。 */
    static String display(AttrValue header, Attribute a) {
        if (header.number() != null) {
            String unit = header.unit() != null ? header.unit() : a.unit();
            return header.number().stripTrailingZeros().toPlainString() + (unit == null ? "" : " " + unit);
        }
        return String.join(", ", header.values());
    }
}
