package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingValidator.NET_UNITS;

import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingDocument.AttrValue;
import com.yuanyuan.product.domain.listing.ListingDocument.SpecRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** listing-md/v1 类目属性校验：必填属性、取值合法性、Specifications 并入属性、净含量（自 ListingValidator 拆分）。 */
final class AttributeChecks extends ListingCheck {

    AttributeChecks(ListingCheck context) {
        super(context);
    }

    void attributes(Map<String, AttrValue> attrs) {
        for (Map.Entry<String, AttrValue> e : new ArrayList<>(attrs.entrySet())) {
            String code = e.getKey();
            String p = "attributes." + code;
            Optional<Attribute> a = category.attribute(code);
            if (a.isEmpty()) {
                issues.field(
                        IssueCode.ENUM_NOT_ALLOWED,
                        p,
                        "\"" + code + "\" is not an attribute of this category.",
                        String.join(
                                ", ",
                                category.nonVariantAttributes().stream()
                                        .map(Attribute::code)
                                        .toList()));
                attrs.remove(code);
                continue;
            }
            if (a.get().isVariant()) {
                issues.field(
                        IssueCode.FIELD_TYPE,
                        p,
                        "\"" + code + "\" is a variant attribute; put it in variants[].variantAttrs.",
                        "variants[].variantAttrs." + code);
                attrs.remove(code);
                continue;
            }
            if (!attributeValue(a.get(), e.getValue(), p)) {
                attrs.remove(code);
            }
        }
        for (Attribute a : category.nonVariantAttributes()) {
            if (a.required() && !attrs.containsKey(a.code())) {
                issues.field(
                        IssueCode.FIELD_REQUIRED,
                        "attributes." + a.code(),
                        "Attribute \"" + a.code() + "\" (" + a.name() + ") is required for this category.",
                        describe(a));
            }
        }
    }

    /** 按输入类型检查属性值；不合法返回 false（已报错）。 */
    boolean attributeValue(Attribute a, AttrValue v, String p) {
        switch (a.inputType()) {
            case "SINGLE" -> {
                if (v.values().size() != 1) {
                    issues.field(IssueCode.FIELD_TYPE, p, "\"" + a.code() + "\" takes a single value.", describe(a));
                    return false;
                }
                if (!a.allowedValues().isEmpty()
                        && !a.allowedValues().contains(v.values().getFirst())) {
                    enumError(p, v.values().getFirst(), a.allowedValues());
                    return false;
                }
            }
            case "MULTI" -> {
                if (v.values().isEmpty()) {
                    issues.field(
                            IssueCode.FIELD_TYPE, p, "\"" + a.code() + "\" needs at least one value.", describe(a));
                    return false;
                }
                for (String s : v.values()) {
                    if (!a.allowedValues().isEmpty() && !a.allowedValues().contains(s)) {
                        enumError(p, s, a.allowedValues());
                        return false;
                    }
                }
            }
            case "NUMBER" -> {
                if (v.number() == null) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            p,
                            "\"" + a.code() + "\" must be a number"
                                    + (a.unit() == null ? "." : " in " + a.unit() + "."),
                            describe(a));
                    return false;
                }
                if (v.unit() != null && (a.unit() == null || !a.unit().equalsIgnoreCase(v.unit()))) {
                    issues.field(
                            IssueCode.UNIT_INVALID,
                            p,
                            "Unit \"" + v.unit() + "\" is not allowed for \"" + a.code() + "\".",
                            a.unit() == null ? "a plain number" : a.unit());
                    return false;
                }
            }
            default -> {
                if (v.values().size() != 1 || v.values().getFirst().length() > 255) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            p,
                            "\"" + a.code() + "\" takes one text value of up to 255 characters.",
                            describe(a));
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Specifications 中能对应属性的行（规则见 {@link SpecificationMatching}）：头部没写则并入属性，写了且不一致则 WARNING
     * SPECIFICATION_CONFLICT（以头部为准）。
     */
    void mergeSpecifications(Map<String, AttrValue> attrs, List<SpecRow> specs) {
        List<Attribute> candidates = category.nonVariantAttributes();
        for (SpecRow row : new ArrayList<>(specs)) {
            Optional<Attribute> matched = SpecificationMatching.match(row.name(), candidates);
            if (matched.isEmpty()) {
                continue;
            }
            Attribute a = matched.get();
            AttrValue header = attrs.get(a.code());
            if (header != null) {
                if (!SpecificationMatching.agrees(a, header, row.value())) {
                    String headerText = SpecificationMatching.display(header, a);
                    issues.section(
                            IssueCode.SPECIFICATION_CONFLICT,
                            "Specifications",
                            row.line(),
                            "Row \"" + row.name() + "\" (" + row.value() + ") matches attributes." + a.code()
                                    + " but disagrees with it (" + headerText + "); the front matter wins.",
                            headerText);
                }
                specs.remove(row);
                continue;
            }
            SpecificationMatching.toValue(a, row.value()).ifPresent(v -> {
                attrs.put(a.code(), v);
                specs.remove(row);
            });
        }
    }

    void netContent(boolean categoryUsable) {
        var nc = doc.netContent();
        if (nc == null) {
            if (categoryUsable && category.netContentRequired() && !issues.has(IssueCode.FIELD_TYPE, "netContent")) {
                issues.field(
                        IssueCode.FIELD_REQUIRED,
                        "netContent",
                        "netContent is required for this category.",
                        "{value, unit: OZ | FL_OZ | LB | CT, unitCount}");
            }
            return;
        }
        if (!missing("netContent.value", nc.value()) && nc.value().signum() <= 0) {
            issues.field(IssueCode.FIELD_TYPE, "netContent.value", "netContent.value must be greater than 0.", "> 0");
        }
        if (!missing("netContent.unit", nc.unit()) && !NET_UNITS.contains(nc.unit())) {
            issues.field(
                    IssueCode.UNIT_INVALID,
                    "netContent.unit",
                    "Unit \"" + nc.unit() + "\" is not allowed.",
                    String.join(" / ", NET_UNITS));
        }
        if (nc.unitCount() != null && nc.unitCount() < 1) {
            issues.field(IssueCode.FIELD_TYPE, "netContent.unitCount", "unitCount must be 1 or greater.", ">= 1");
        }
    }
}
