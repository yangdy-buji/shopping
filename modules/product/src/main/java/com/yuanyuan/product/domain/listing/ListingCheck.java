package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * listing-md/v1 校验的公共上下文与工具（{@link ListingValidator} 拆分出的各段校验共用）：解析结果、外部事实、Issue 收集器，
 * 以及“必填 / 枚举 / 超长”等统一报错方式。各段校验类继承本类，按顺序执行，共享同一个 {@link Issues}。
 */
abstract class ListingCheck {
    final ListingDocument doc;
    final Set<String> present;
    final ValidationLookups lookups;
    final Issues issues;
    final Map<String, Integer> sectionLines;
    final List<String> rawLines;
    /** 类目校验通过后的叶子类目；类目不可用时为空。 */
    Category category;

    ListingCheck(ListingMarkdownParser.Parsed parsed, ValidationLookups lookups, Issues issues) {
        this.doc = parsed.doc();
        this.present = parsed.presentFields();
        this.lookups = lookups;
        this.issues = issues;
        this.sectionLines = parsed.sectionLines();
        this.rawLines = parsed.rawLines();
    }

    /** 后续各段沿用同一上下文（含已解析的类目）。 */
    ListingCheck(ListingCheck context) {
        this.doc = context.doc;
        this.present = context.present;
        this.lookups = context.lookups;
        this.issues = context.issues;
        this.sectionLines = context.sectionLines;
        this.rawLines = context.rawLines;
        this.category = context.category;
    }

    boolean sectionPresent(String section) {
        return parsedSectionLine(section) != null;
    }

    Integer parsedSectionLine(String section) {
        return sectionLines.get(section);
    }

    boolean missing(String path, Object value) {
        if (value == null || value instanceof String s && s.isBlank()) {
            if (!issues.has(IssueCode.FIELD_TYPE, path)
                    && !issues.has(IssueCode.UNIT_INVALID, path)
                    && !issues.has(IssueCode.FIELD_REQUIRED, path)) {
                issues.field(IssueCode.FIELD_REQUIRED, path, "Field \"" + path + "\" is required.", path);
            }
            return true;
        }
        return false;
    }

    void enumError(String path, String value, List<String> allowed) {
        issues.field(
                IssueCode.ENUM_NOT_ALLOWED,
                path,
                "\"" + value + "\" is not allowed for \"" + path + "\".",
                String.join(" | ", allowed.size() > 40 ? allowed.subList(0, 40) : allowed));
    }

    void tooLong(String path, int max) {
        issues.field(
                IssueCode.FIELD_TYPE,
                path,
                "\"" + path + "\" is longer than " + max + " characters.",
                "<= " + max + " characters");
    }

    static boolean positive(BigDecimal v, BigDecimal max) {
        return v.signum() > 0 && v.compareTo(max) <= 0;
    }

    static String describe(Attribute a) {
        return switch (a.inputType()) {
            case "SINGLE" -> "one of: " + String.join(" | ", a.allowedValues());
            case "MULTI" -> "a list of: " + String.join(" | ", a.allowedValues());
            case "NUMBER" -> "a number" + (a.unit() == null ? "" : " in " + a.unit());
            default -> "text up to 255 characters";
        };
    }

    static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    static String abbreviate(String s) {
        return s.length() > 60 ? s.substring(0, 57) + "..." : s;
    }
}
