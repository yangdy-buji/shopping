package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.domain.listing.ListingDocument.AttrValue;
import com.yuanyuan.product.domain.listing.ListingDocument.Compliance;
import com.yuanyuan.product.domain.listing.ListingDocument.Image;
import com.yuanyuan.product.domain.listing.ListingDocument.NetContent;
import com.yuanyuan.product.domain.listing.ListingDocument.Offer;
import com.yuanyuan.product.domain.listing.ListingDocument.ReturnPolicy;
import com.yuanyuan.product.domain.listing.ListingDocument.ServiceOption;
import com.yuanyuan.product.domain.listing.ListingDocument.ShipRestriction;
import com.yuanyuan.product.domain.listing.ListingDocument.Variant;
import com.yuanyuan.product.domain.listing.YamlTree.Y;
import com.yuanyuan.product.domain.listing.YamlTree.YMap;
import com.yuanyuan.product.domain.listing.YamlTree.YScalar;
import com.yuanyuan.product.domain.listing.YamlTree.YSeq;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * listing-md/v1 的 YAML 头部绑定：把 YAML 树绑定到文档模型；类型不对的字段置空并报 FIELD_TYPE / UNIT_INVALID。
 * 从 {@link ListingMarkdownParser} 拆出（2026-11-02 review 跟进 D），必填与业务规则仍由 {@link ListingValidator} 负责。
 */
final class ListingYamlBinder {

    private static final Pattern NUMBER_WITH_UNIT = ListingMarkdownParser.NUMBER_WITH_UNIT;
    private final Issues issues;
    private final Map<String, Integer> lines;
    private final Set<String> present;

    ListingYamlBinder(Issues issues, Map<String, Integer> lines, Set<String> present) {
        this.issues = issues;
        this.lines = lines;
        this.present = present;
    }

    ListingDocument bind(YMap root, ListingMarkdownParser.Body body) {
        index(root, "");
        for (String dup : root.duplicateKeys()) {
            issues.field(IssueCode.FIELD_TYPE, dup, "Field \"" + dup + "\" appears more than once.", "unique keys");
        }
        for (String key : root.entries().keySet()) {
            if (!ListingMarkdownParser.TOP_LEVEL_FIELDS.contains(key)) {
                issues.field(
                        IssueCode.FIELD_TYPE,
                        IssueSeverity.WARNING,
                        key,
                        "Unknown field \"" + key + "\" is ignored.",
                        String.join(", ", ListingMarkdownParser.TOP_LEVEL_FIELDS));
            }
        }
        Map<String, Y> e = root.entries();
        return new ListingDocument(
                str(e, "specVersion", "specVersion"),
                str(e, "categorySpecEtag", "categorySpecEtag"),
                str(e, "externalRef", "externalRef"),
                integer(e, "revision", "revision"),
                longValue(e, "categoryId", "categoryId"),
                str(e, "brand", "brand"),
                str(e, "modelNumber", "modelNumber"),
                variants(e.get("variants")),
                attributes(e.get("attributes")),
                netContent(e.get("netContent")),
                images(e.get("images")),
                compliance(e.get("compliance")),
                shipRestriction(e.get("shipRestriction")),
                offer(e.get("offer")),
                serviceOptions(e.get("serviceOptions")),
                Boolean.TRUE.equals(bool(e, "publish", "publish")),
                body.title(),
                body.keyFeatures(),
                body.description(),
                body.specifications(),
                body.inTheBox(),
                body.sources());
    }

    /** 记录每个字段路径的行号与“已出现”集合（null 值不算出现）。 */
    private void index(Y y, String path) {
        if (!path.isEmpty()) {
            lines.put(path, y.line());
            if (!(y instanceof YScalar s && s.isNull())) {
                present.add(path);
            }
        }
        if (y instanceof YMap m) {
            m.entries().forEach((k, v) -> index(v, path.isEmpty() ? k : path + "." + k));
        } else if (y instanceof YSeq s) {
            for (int i = 0; i < s.items().size(); i++) {
                index(s.items().get(i), path + "[" + i + "]");
            }
        }
    }

    private List<Variant> variants(Y y) {
        List<YMap> items = mapList(y, "variants");
        if (items == null) {
            return null;
        }
        List<Variant> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            YMap m = items.get(i);
            String p = "variants[" + i + "]";
            if (m == null) {
                out.add(new Variant(null, null, null, Map.of(), null, null, null));
                continue;
            }
            unknownKeys(
                    m,
                    p,
                    List.of(
                            "offerId",
                            "sellerSku",
                            "gtin",
                            "variantAttrs",
                            "weightLb",
                            "packageDimsIn",
                            "handlingDays"));
            Map<String, Y> e = m.entries();
            out.add(new Variant(
                    longValue(e, "offerId", p + ".offerId"),
                    str(e, "sellerSku", p + ".sellerSku"),
                    gtin(e.get("gtin"), p + ".gtin"),
                    stringMap(e.get("variantAttrs"), p + ".variantAttrs"),
                    measure(e.get("weightLb"), p + ".weightLb", Set.of("lb", "lbs")),
                    dims(e.get("packageDimsIn"), p + ".packageDimsIn"),
                    integer(e, "handlingDays", p + ".handlingDays")));
        }
        return out;
    }

    private String gtin(Y y, String path) {
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (y instanceof YScalar s) {
            if (!"STR".equals(s.kind())) {
                // 未加引号的 GTIN 被当作数字，前导 0 会丢失
                issues.field(
                        IssueCode.FIELD_TYPE,
                        path,
                        "Write gtin as a quoted string.",
                        "\"00812345678901\" (quoted, 12, 13 or 14 digits)");
                return null;
            }
            return s.value().trim();
        }
        typeError(path, "string");
        return null;
    }

    private Map<String, AttrValue> attributes(Y y) {
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return Map.of();
        }
        if (!(y instanceof YMap m)) {
            typeError("attributes", "mapping of attribute code to value");
            return Map.of();
        }
        Map<String, AttrValue> out = new LinkedHashMap<>();
        m.entries().forEach((code, v) -> {
            String p = "attributes." + code;
            if (v instanceof YScalar s) {
                if (s.isNull()) {
                    return;
                }
                if ("INT".equals(s.kind()) || "FLOAT".equals(s.kind())) {
                    out.put(code, new AttrValue(List.of(s.value()), new BigDecimal(s.value()), null));
                } else {
                    Matcher nm = NUMBER_WITH_UNIT.matcher(s.value());
                    if (nm.matches() && nm.group(2) != null) {
                        out.put(
                                code,
                                new AttrValue(
                                        List.of(s.value().trim()),
                                        new BigDecimal(nm.group(1)),
                                        nm.group(2).trim()));
                    } else {
                        out.put(code, AttrValue.text(s.value().trim()));
                    }
                }
            } else if (v instanceof YSeq seq) {
                List<String> values = new ArrayList<>();
                for (Y item : seq.items()) {
                    if (item instanceof YScalar is && !is.isNull()) {
                        values.add(is.value().trim());
                    } else {
                        typeError(p, "a list of plain values");
                    }
                }
                out.put(code, new AttrValue(values, null, null));
            } else {
                typeError(p, "a value or a list of values");
            }
        });
        return out;
    }

    private NetContent netContent(Y y) {
        YMap m = map(y, "netContent");
        if (m == null) {
            return null;
        }
        unknownKeys(m, "netContent", List.of("value", "unit", "unitCount"));
        Map<String, Y> e = m.entries();
        return new NetContent(
                decimal(e, "value", "netContent.value"),
                str(e, "unit", "netContent.unit"),
                integer(e, "unitCount", "netContent.unitCount"));
    }

    private List<Image> images(Y y) {
        List<YMap> items = mapList(y, "images");
        if (items == null) {
            return null;
        }
        List<Image> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            YMap m = items.get(i);
            String p = "images[" + i + "]";
            if (m == null) {
                out.add(new Image(null, null, null, List.of(), null, null));
                continue;
            }
            unknownKeys(m, p, List.of("url", "uploadId", "role", "variantSkus", "altText", "source"));
            Map<String, Y> e = m.entries();
            out.add(new Image(
                    str(e, "url", p + ".url"),
                    str(e, "uploadId", p + ".uploadId"),
                    str(e, "role", p + ".role"),
                    strings(e.get("variantSkus"), p + ".variantSkus"),
                    str(e, "altText", p + ".altText"),
                    str(e, "source", p + ".source")));
        }
        return out;
    }

    /**
     * 绑定 frontmatter 的 compliance 段（没有时为 null；未知键与类型错误记问题）：prop65、hazmat（可写 NONE / 布尔 / 类别字符串，
     * 或 {hazmatClass, unNumber}）、batteries（只写 contained 时换算为 IN_EQUIPMENT / STANDALONE）、children、ageRestricted。
     */
    private Compliance compliance(Y y) {
        YMap m = map(y, "compliance");
        if (m == null) {
            return null;
        }
        unknownKeys(m, "compliance", List.of("prop65", "hazmat", "batteries", "children", "ageRestricted"));
        Map<String, Y> e = m.entries();
        Compliance.Prop65 prop65 = null;
        YMap p65 = map(e.get("prop65"), "compliance.prop65");
        if (p65 != null) {
            unknownKeys(p65, "compliance.prop65", List.of("required", "warningType", "chemicals"));
            prop65 = new Compliance.Prop65(
                    bool(p65.entries(), "required", "compliance.prop65.required"),
                    str(p65.entries(), "warningType", "compliance.prop65.warningType"),
                    strings(p65.entries().get("chemicals"), "compliance.prop65.chemicals"));
        }
        Compliance.Hazmat hazmat = null;
        Y hz = e.get("hazmat");
        if (hz instanceof YScalar s && !s.isNull()) {
            if (s.value().equalsIgnoreCase("NONE") || "BOOL".equals(s.kind()) && !Boolean.parseBoolean(s.value())) {
                hazmat = new Compliance.Hazmat(false, null, null);
            } else {
                hazmat = new Compliance.Hazmat(true, s.value().trim(), null);
            }
        } else if (hz instanceof YMap hm) {
            unknownKeys(hm, "compliance.hazmat", List.of("hazmatClass", "unNumber"));
            String cls = str(hm.entries(), "hazmatClass", "compliance.hazmat.hazmatClass");
            hazmat = new Compliance.Hazmat(
                    cls != null && !cls.equalsIgnoreCase("NONE"),
                    cls,
                    str(hm.entries(), "unNumber", "compliance.hazmat.unNumber"));
        } else if (hz != null && !(hz instanceof YScalar)) {
            typeError("compliance.hazmat", "NONE or {hazmatClass, unNumber}");
        }
        Compliance.Batteries batteries = null;
        YMap bt = map(e.get("batteries"), "compliance.batteries");
        if (bt != null) {
            unknownKeys(bt, "compliance.batteries", List.of("type", "packing", "contained", "wattHours"));
            String packing = str(bt.entries(), "packing", "compliance.batteries.packing");
            Boolean contained = bool(bt.entries(), "contained", "compliance.batteries.contained");
            if (packing == null && contained != null) {
                packing = contained ? "IN_EQUIPMENT" : "STANDALONE";
            }
            batteries = new Compliance.Batteries(
                    str(bt.entries(), "type", "compliance.batteries.type"),
                    packing,
                    decimal(bt.entries(), "wattHours", "compliance.batteries.wattHours"));
        }
        Compliance.Children children = null;
        YMap ch = map(e.get("children"), "compliance.children");
        if (ch != null) {
            unknownKeys(ch, "compliance.children", List.of("isChildrenProduct", "cpsiaCertNo", "minAgeMonths"));
            children = new Compliance.Children(
                    bool(ch.entries(), "isChildrenProduct", "compliance.children.isChildrenProduct"),
                    str(ch.entries(), "cpsiaCertNo", "compliance.children.cpsiaCertNo"),
                    integer(ch.entries(), "minAgeMonths", "compliance.children.minAgeMonths"));
        }
        Compliance.AgeRestriction age = null;
        YMap ar = map(e.get("ageRestricted"), "compliance.ageRestricted");
        if (ar != null) {
            unknownKeys(ar, "compliance.ageRestricted", List.of("minAge"));
            age = new Compliance.AgeRestriction(integer(ar.entries(), "minAge", "compliance.ageRestricted.minAge"));
        }
        return new Compliance(prop65, hazmat, batteries, children, age);
    }

    private ShipRestriction shipRestriction(Y y) {
        YMap m = map(y, "shipRestriction");
        if (m == null) {
            return null;
        }
        unknownKeys(m, "shipRestriction", List.of("blockedStates", "noPoBox", "noApoFpo"));
        Map<String, Y> e = m.entries();
        List<String> states = strings(e.get("blockedStates"), "shipRestriction.blockedStates");
        return new ShipRestriction(
                states == null ? Set.of() : new LinkedHashSet<>(states),
                bool(e, "noPoBox", "shipRestriction.noPoBox"),
                bool(e, "noApoFpo", "shipRestriction.noApoFpo"));
    }

    private Offer offer(Y y) {
        YMap m = map(y, "offer");
        if (m == null) {
            return null;
        }
        unknownKeys(
                m,
                "offer",
                List.of(
                        "itemCondition",
                        "fulfillmentType",
                        "deliveryModes",
                        "freightTemplateId",
                        "warrantyTermsId",
                        "returnPolicy",
                        "titleSuffix",
                        "fulfillmentConfig"));
        Map<String, Y> e = m.entries();
        ReturnPolicy rp = null;
        YMap r = map(e.get("returnPolicy"), "offer.returnPolicy");
        if (r != null) {
            unknownKeys(
                    r,
                    "offer.returnPolicy",
                    List.of("returnable", "returnDays", "buyerPaysReturnShipping", "exemptReason"));
            rp = new ReturnPolicy(
                    bool(r.entries(), "returnable", "offer.returnPolicy.returnable"),
                    integer(r.entries(), "returnDays", "offer.returnPolicy.returnDays"),
                    bool(r.entries(), "buyerPaysReturnShipping", "offer.returnPolicy.buyerPaysReturnShipping"),
                    str(r.entries(), "exemptReason", "offer.returnPolicy.exemptReason"));
        }
        return new Offer(
                str(e, "itemCondition", "offer.itemCondition"),
                str(e, "fulfillmentType", "offer.fulfillmentType"),
                strings(e.get("deliveryModes"), "offer.deliveryModes"),
                longValue(e, "freightTemplateId", "offer.freightTemplateId"),
                longValue(e, "warrantyTermsId", "offer.warrantyTermsId"),
                rp,
                str(e, "titleSuffix", "offer.titleSuffix"),
                plainMap(e.get("fulfillmentConfig"), "offer.fulfillmentConfig"));
    }

    /** 任意 YAML 映射转为普通 Map（标量按 BOOL / INT / FLOAT 转成布尔、整数、小数，其余为字符串）；类型不对报错返回 null。 */
    private Map<String, Object> plainMap(Y y, String path) {
        YMap m = map(y, path);
        if (m == null) {
            return null;
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        m.entries().forEach((k, v) -> out.put(k, plain(v)));
        return out;
    }

    private static Object plain(Y y) {
        if (y instanceof YScalar s) {
            if (s.isNull()) {
                return null;
            }
            String v = s.value().trim();
            try {
                return switch (s.kind()) {
                    case "BOOL" -> Boolean.parseBoolean(v.toLowerCase(java.util.Locale.ROOT));
                    case "INT" -> Long.parseLong(v.replace("_", ""));
                    case "FLOAT" -> new java.math.BigDecimal(v.replace("_", ""));
                    default -> v;
                };
            } catch (NumberFormatException e) {
                return v;
            }
        }
        if (y instanceof YSeq seq) {
            List<Object> out = new ArrayList<>();
            seq.items().forEach(i -> out.add(plain(i)));
            return out;
        }
        if (y instanceof YMap m) {
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            m.entries().forEach((k, v) -> out.put(k, plain(v)));
            return out;
        }
        return null;
    }

    private List<ServiceOption> serviceOptions(Y y) {
        List<YMap> items = mapList(y, "serviceOptions");
        if (items == null) {
            return null;
        }
        List<ServiceOption> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            YMap m = items.get(i);
            String p = "serviceOptions[" + i + "]";
            if (m == null) {
                continue;
            }
            unknownKeys(m, p, List.of("serviceOfferId", "mode"));
            out.add(new ServiceOption(
                    longValue(m.entries(), "serviceOfferId", p + ".serviceOfferId"),
                    str(m.entries(), "mode", p + ".mode")));
        }
        return out;
    }

    // ------------------------------------------------------------ 基本类型

    /**
     * 固定结构的对象里写了协议没有的键（写错名或写错位置，如把 serviceOptions 写进 offer）：与顶层未知字段同样报 FIELD_TYPE
     * WARNING，不阻断，Agent 能看到被忽略了什么（变更 iteration-5 #793）。自由键的映射（attributes、variantAttrs、
     * offer.fulfillmentConfig）不查。
     */
    private void unknownKeys(YMap m, String path, List<String> known) {
        for (String key : m.entries().keySet()) {
            if (!known.contains(key)) {
                String p = path + "." + key;
                issues.field(
                        IssueCode.FIELD_TYPE,
                        IssueSeverity.WARNING,
                        p,
                        "Unknown field \"" + p + "\" is ignored.",
                        String.join(", ", known));
            }
        }
    }

    private void typeError(String path, String expected) {
        issues.field(IssueCode.FIELD_TYPE, path, "Field \"" + path + "\" must be " + expected + ".", expected);
    }

    private YMap map(Y y, String path) {
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (y instanceof YMap m) {
            return m;
        }
        typeError(path, "a mapping");
        return null;
    }

    /** 对象列表；元素不是对象的位置为 null（已报错）。 */
    private List<YMap> mapList(Y y, String path) {
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (!(y instanceof YSeq seq)) {
            typeError(path, "a list");
            return null;
        }
        List<YMap> out = new ArrayList<>();
        for (int i = 0; i < seq.items().size(); i++) {
            Y item = seq.items().get(i);
            if (item instanceof YMap m) {
                out.add(m);
            } else {
                typeError(path + "[" + i + "]", "a mapping");
                out.add(null);
            }
        }
        return out;
    }

    private String str(Map<String, Y> e, String key, String path) {
        Y y = e.get(key);
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (y instanceof YScalar s) {
            return s.value().trim();
        }
        typeError(path, "a string");
        return null;
    }

    private List<String> strings(Y y, String path) {
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (y instanceof YScalar s) {
            return List.of(s.value().trim()); // 单个值视为一个元素的列表
        }
        if (!(y instanceof YSeq seq)) {
            typeError(path, "a list of strings");
            return null;
        }
        List<String> out = new ArrayList<>();
        for (Y item : seq.items()) {
            if (item instanceof YScalar is && !is.isNull()) {
                out.add(is.value().trim());
            } else {
                typeError(path, "a list of strings");
                return null;
            }
        }
        return out;
    }

    private Map<String, String> stringMap(Y y, String path) {
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return Map.of();
        }
        if (!(y instanceof YMap m)) {
            typeError(path, "a mapping of attribute code to value");
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        m.entries().forEach((k, v) -> {
            if (v instanceof YScalar s && !s.isNull()) {
                out.put(k, s.value().trim());
            } else if (!(v instanceof YScalar)) {
                typeError(path + "." + k, "a single value");
            }
        });
        return out;
    }

    private Integer integer(Map<String, Y> e, String key, String path) {
        Y y = e.get(key);
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (y instanceof YScalar s
                && ("INT".equals(s.kind()) || s.value().trim().matches("-?\\d{1,9}"))) {
            try {
                return Integer.parseInt(s.value().trim().replace("_", ""));
            } catch (NumberFormatException ex) {
                // 落到下面
            }
        }
        typeError(path, "an integer");
        return null;
    }

    private Long longValue(Map<String, Y> e, String key, String path) {
        Y y = e.get(key);
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        // 雪花 id 为 19 位（类目、保修条款、offer 的 id 都是）；超出 long 范围按类型错误
        if (y instanceof YScalar s && s.value().trim().matches("\\d{1,19}")) {
            try {
                return Long.parseLong(s.value().trim());
            } catch (NumberFormatException ex) {
                // 落到下面
            }
        }
        typeError(path, "a positive integer id");
        return null;
    }

    private BigDecimal decimal(Map<String, Y> e, String key, String path) {
        Y y = e.get(key);
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (y instanceof YScalar s && s.value().trim().matches("-?\\d+(\\.\\d+)?")) {
            return new BigDecimal(s.value().trim());
        }
        typeError(path, "a number");
        return null;
    }

    private Boolean bool(Map<String, Y> e, String key, String path) {
        Y y = e.get(key);
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (y instanceof YScalar s && "BOOL".equals(s.kind())) {
            String v = s.value().trim().toLowerCase(Locale.ROOT);
            return v.equals("true") || v.equals("yes") || v.equals("on") || v.equals("y");
        }
        typeError(path, "true or false");
        return null;
    }

    /** 数值，可写成带单位的字符串（如 "1.2 lb"）；单位不在允许范围内报 UNIT_INVALID。 */
    private BigDecimal measure(Y y, String path, Set<String> units) {
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (y instanceof YScalar s) {
            if ("INT".equals(s.kind()) || "FLOAT".equals(s.kind())) {
                try {
                    return new BigDecimal(s.value().trim());
                } catch (NumberFormatException ex) {
                    typeError(path, "a number");
                    return null;
                }
            }
            Matcher m = NUMBER_WITH_UNIT.matcher(s.value());
            if (m.matches()) {
                String unit = m.group(2) == null
                        ? null
                        : m.group(2).trim().toLowerCase(Locale.ROOT).replace("\"", "in");
                if (unit != null && !unit.isEmpty() && !units.contains(unit)) {
                    issues.field(
                            IssueCode.UNIT_INVALID,
                            path,
                            "Unit \"" + m.group(2).trim() + "\" is not allowed here.",
                            String.join(" / ", units));
                    return null;
                }
                return new BigDecimal(m.group(1));
            }
        }
        typeError(path, "a number");
        return null;
    }

    private List<BigDecimal> dims(Y y, String path) {
        if (y == null || y instanceof YScalar s && s.isNull()) {
            return null;
        }
        if (!(y instanceof YSeq seq)) {
            typeError(path, "a list of three numbers in inches [length, width, height]");
            return null;
        }
        List<BigDecimal> out = new ArrayList<>();
        for (int i = 0; i < seq.items().size(); i++) {
            BigDecimal v = measure(seq.items().get(i), path + "[" + i + "]", Set.of("in", "inch", "inches"));
            if (v == null) {
                return null;
            }
            out.add(v);
        }
        if (out.size() != 3) {
            typeError(path, "a list of three numbers in inches [length, width, height]");
            return null;
        }
        return out;
    }
}
