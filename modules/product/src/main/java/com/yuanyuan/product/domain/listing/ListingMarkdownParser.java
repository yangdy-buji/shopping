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
import com.yuanyuan.product.domain.listing.ListingDocument.SpecRow;
import com.yuanyuan.product.domain.listing.ListingDocument.Variant;
import com.yuanyuan.product.domain.listing.YamlTree.Y;
import com.yuanyuan.product.domain.listing.YamlTree.YMap;
import com.yuanyuan.product.domain.listing.YamlTree.YScalar;
import com.yuanyuan.product.domain.listing.YamlTree.YSeq;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * listing-md/v1 解析器：YAML 头部 + 固定二级标题的正文。只做结构与类型（MD_PARSE_ERROR、SECTION_*、FIELD_TYPE、UNIT_INVALID），
 * 必填、枚举与业务规则由 {@link ListingValidator} 按类目规范检查。每个字段记录原文行号，问题定位到字段路径与行。
 */
public final class ListingMarkdownParser {

    /** 正文章节，顺序固定。 */
    public static final List<String> SECTIONS =
            List.of("Title", "Key Features", "Description", "Specifications", "In the Box", "Sources");

    public static final Set<String> REQUIRED_SECTIONS = Set.of("Title", "Key Features", "Description", "Sources");

    static final Set<String> TOP_LEVEL_FIELDS = Set.of(
            "specVersion",
            "categorySpecEtag",
            "externalRef",
            "revision",
            "categoryId",
            "brand",
            "modelNumber",
            "variants",
            "attributes",
            "netContent",
            "images",
            "compliance",
            "shipRestriction",
            "offer",
            "serviceOptions",
            "publish");

    private static final Pattern HEADING = Pattern.compile("^##\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern LIST_ITEM = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern NUMBER_WITH_UNIT =
            Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*([A-Za-z_\" ]+)?\\s*$");

    /** 解析结果：doc 在头部无法解析时为空。 */
    public record Parsed(
            ListingDocument doc,
            Map<String, Integer> fieldLines,
            Map<String, Integer> sectionLines,
            Set<String> presentFields,
            List<com.yuanyuan.product.api.ListingProtocolApi.Issue> issues,
            List<String> rawLines) {

        public boolean fatal() {
            return doc == null;
        }
    }

    public Parsed parse(String markdown) {
        Map<String, Integer> fieldLines = new HashMap<>();
        Map<String, Integer> sectionLines = new LinkedHashMap<>();
        Issues issues = new Issues(fieldLines, sectionLines);
        Set<String> present = new LinkedHashSet<>();
        String text = markdown == null ? "" : markdown.replace("\r\n", "\n").replace('\r', '\n');
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        String[] lines = text.split("\n", -1);

        // 头部：第一条非空行必须是 ---，到下一条 --- 为止
        int start = 0;
        while (start < lines.length && lines[start].isBlank()) {
            start++;
        }
        if (start >= lines.length || !lines[start].trim().equals("---")) {
            issues.section(
                    IssueCode.MD_PARSE_ERROR,
                    null,
                    start + 1,
                    "The document must start with YAML front matter enclosed in --- lines.",
                    "---\\n<YAML>\\n---");
            return new Parsed(null, fieldLines, sectionLines, present, issues.list(), List.of(lines));
        }
        int end = -1;
        for (int i = start + 1; i < lines.length; i++) {
            if (lines[i].trim().equals("---")) {
                end = i;
                break;
            }
        }
        if (end < 0) {
            issues.section(
                    IssueCode.MD_PARSE_ERROR,
                    null,
                    start + 1,
                    "The YAML front matter is not closed with a --- line.",
                    "---\\n<YAML>\\n---");
            return new Parsed(null, fieldLines, sectionLines, present, issues.list(), List.of(lines));
        }
        String yaml = String.join("\n", java.util.Arrays.copyOfRange(lines, start + 1, end));
        YamlTree.Result yr = YamlTree.parse(yaml, start + 1);
        if (yr.failure() != null) {
            issues.section(
                    IssueCode.MD_PARSE_ERROR,
                    null,
                    yr.failure().line(),
                    yr.failure().message(),
                    "valid YAML");
            return new Parsed(null, fieldLines, sectionLines, present, issues.list(), List.of(lines));
        }
        Binder b = new Binder(issues, fieldLines, present);
        Body body = parseBody(lines, end + 1, issues, sectionLines);
        ListingDocument doc = b.bind(yr.root(), body);
        return new Parsed(doc, fieldLines, sectionLines, present, issues.list(), List.of(lines));
    }

    // ---------------------------------------------------------------- 正文

    record Body(
            String title,
            List<String> keyFeatures,
            String description,
            List<SpecRow> specifications,
            List<String> inTheBox,
            List<String> sources) {}

    private record Section(String name, int headingLine, List<String> lines, int firstLine) {}

    private static Body parseBody(String[] lines, int from, Issues issues, Map<String, Integer> sectionLines) {
        List<Section> sections = new ArrayList<>();
        Section current = null;
        boolean inFence = false;
        for (int i = from; i < lines.length; i++) {
            String l = lines[i];
            if (l.trim().startsWith("```")) {
                inFence = !inFence;
            }
            Matcher h = inFence ? null : HEADING.matcher(l);
            if (h != null && h.matches() && !l.startsWith("###")) {
                String raw = h.group(1).trim();
                String name = canonical(raw);
                if (name == null) {
                    issues.section(
                            IssueCode.SECTION_ORDER,
                            raw,
                            i + 1,
                            "Unknown section \"" + raw + "\".",
                            String.join(", ", SECTIONS));
                    current = new Section(raw, i + 1, new ArrayList<>(), i + 2);
                    continue; // 未知章节的内容丢弃
                }
                if (sectionLines.containsKey(name)) {
                    issues.section(
                            IssueCode.SECTION_ORDER,
                            name,
                            i + 1,
                            "Section \"" + name + "\" appears more than once.",
                            "each section once");
                    current = new Section(name, i + 1, new ArrayList<>(), i + 2);
                    continue;
                }
                sectionLines.put(name, i + 1);
                current = new Section(name, i + 1, new ArrayList<>(), i + 2);
                sections.add(current);
                continue;
            }
            if (current == null) {
                if (!l.isBlank()) {
                    issues.section(
                            IssueCode.SECTION_ORDER,
                            IssueSeverity.WARNING,
                            null,
                            i + 1,
                            "Text before the first section is ignored.",
                            "## Title");
                    current = new Section("", i + 1, new ArrayList<>(), i + 1); // 吞掉后续文本，只报一次
                }
                continue;
            }
            current.lines().add(l);
        }
        // 顺序与缺失
        int last = -1;
        for (Section s : sections) {
            int idx = SECTIONS.indexOf(s.name());
            if (idx < last) {
                issues.section(
                        IssueCode.SECTION_ORDER,
                        s.name(),
                        s.headingLine(),
                        "Section \"" + s.name() + "\" is out of order.",
                        String.join(", ", SECTIONS));
            }
            last = Math.max(last, idx);
        }
        for (String req : SECTIONS) {
            if (REQUIRED_SECTIONS.contains(req) && !sectionLines.containsKey(req)) {
                issues.section(
                        IssueCode.SECTION_MISSING, req, null, "Section \"## " + req + "\" is missing.", "## " + req);
            }
        }
        Map<String, Section> byName = new HashMap<>();
        sections.forEach(s -> byName.put(s.name(), s));

        String title = null;
        Section t = byName.get("Title");
        if (t != null) {
            List<String> nonBlank = t.lines().stream()
                    .filter(x -> !x.isBlank())
                    .map(String::trim)
                    .toList();
            if (nonBlank.size() > 1) {
                issues.section(
                        IssueCode.FIELD_TYPE,
                        "Title",
                        t.headingLine(),
                        "Title must be a single line of plain text.",
                        "one line");
            }
            title = nonBlank.isEmpty() ? "" : nonBlank.getFirst();
        }
        List<String> features = list(byName.get("Key Features"), issues);
        String description = null;
        Section d = byName.get("Description");
        if (d != null) {
            description = String.join("\n", d.lines()).strip();
        }
        List<SpecRow> specs = table(byName.get("Specifications"), issues);
        List<String> inTheBox = list(byName.get("In the Box"), issues);
        List<String> sources = new ArrayList<>();
        Section src = byName.get("Sources");
        if (src != null) {
            for (String l : src.lines()) {
                if (l.isBlank()) {
                    continue;
                }
                Matcher m = LIST_ITEM.matcher(l);
                sources.add(m.matches() ? m.group(1).trim() : l.trim());
            }
        }
        return new Body(title, features, description, specs, inTheBox, sources);
    }

    private static String canonical(String raw) {
        for (String s : SECTIONS) {
            if (s.equalsIgnoreCase(raw)) {
                return s;
            }
        }
        return null;
    }

    private static List<String> list(Section s, Issues issues) {
        if (s == null) {
            return null;
        }
        List<String> items = new ArrayList<>();
        for (int i = 0; i < s.lines().size(); i++) {
            String l = s.lines().get(i);
            if (l.isBlank()) {
                continue;
            }
            Matcher m = LIST_ITEM.matcher(l);
            if (m.matches()) {
                items.add(m.group(1).trim());
            } else if (!items.isEmpty() && Character.isWhitespace(l.charAt(0))) {
                // 列表项的续行
                items.set(items.size() - 1, items.getLast() + " " + l.trim());
            } else {
                issues.section(
                        IssueCode.FIELD_TYPE,
                        s.name(),
                        s.firstLine() + i,
                        "Section \"" + s.name() + "\" must be a bulleted list.",
                        "- item");
            }
        }
        return items;
    }

    private static List<SpecRow> table(Section s, Issues issues) {
        if (s == null) {
            return List.of();
        }
        List<SpecRow> rows = new ArrayList<>();
        boolean header = false;
        boolean separator = false;
        for (int i = 0; i < s.lines().size(); i++) {
            String l = s.lines().get(i).trim();
            int line = s.firstLine() + i;
            if (l.isEmpty()) {
                continue;
            }
            if (!l.startsWith("|")) {
                issues.section(
                        IssueCode.FIELD_TYPE,
                        "Specifications",
                        line,
                        "Specifications must be a two-column table (Name | Value).",
                        "| Name | Value |");
                continue;
            }
            String[] cells = cells(l);
            if (!header) {
                header = true;
                if (cells.length != 2 || !cells[0].equalsIgnoreCase("Name") || !cells[1].equalsIgnoreCase("Value")) {
                    issues.section(
                            IssueCode.FIELD_TYPE,
                            "Specifications",
                            line,
                            "The table header must be | Name | Value |.",
                            "| Name | Value |");
                }
                continue;
            }
            if (!separator && l.matches("^\\|?\\s*:?-{3,}:?\\s*\\|\\s*:?-{3,}:?\\s*\\|?$")) {
                separator = true;
                continue;
            }
            if (cells.length != 2 || cells[0].isBlank()) {
                issues.section(
                        IssueCode.FIELD_TYPE,
                        "Specifications",
                        line,
                        "Each row must have a name and a value.",
                        "| Name | Value |");
                continue;
            }
            rows.add(new SpecRow(cells[0], cells[1], line));
        }
        return rows;
    }

    private static String[] cells(String row) {
        String r = row.trim();
        if (r.startsWith("|")) {
            r = r.substring(1);
        }
        if (r.endsWith("|")) {
            r = r.substring(0, r.length() - 1);
        }
        String[] parts = r.split("(?<!\\\\)\\|", -1);
        for (int i = 0; i < parts.length; i++) {
            parts[i] = parts[i].trim().replace("\\|", "|");
        }
        return parts;
    }

    // ---------------------------------------------------------------- 头部绑定

    /** 把 YAML 树绑定到文档模型；类型不对的字段置空并报 FIELD_TYPE / UNIT_INVALID。 */
    static final class Binder {
        private final Issues issues;
        private final Map<String, Integer> lines;
        private final Set<String> present;

        Binder(Issues issues, Map<String, Integer> lines, Set<String> present) {
            this.issues = issues;
            this.lines = lines;
            this.present = present;
        }

        ListingDocument bind(YMap root, Body body) {
            index(root, "");
            for (String dup : root.duplicateKeys()) {
                issues.field(IssueCode.FIELD_TYPE, dup, "Field \"" + dup + "\" appears more than once.", "unique keys");
            }
            for (String key : root.entries().keySet()) {
                if (!TOP_LEVEL_FIELDS.contains(key)) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            IssueSeverity.WARNING,
                            key,
                            "Unknown field \"" + key + "\" is ignored.",
                            String.join(", ", TOP_LEVEL_FIELDS));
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

        private Compliance compliance(Y y) {
            YMap m = map(y, "compliance");
            if (m == null) {
                return null;
            }
            Map<String, Y> e = m.entries();
            Compliance.Prop65 prop65 = null;
            YMap p65 = map(e.get("prop65"), "compliance.prop65");
            if (p65 != null) {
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
                children = new Compliance.Children(
                        bool(ch.entries(), "isChildrenProduct", "compliance.children.isChildrenProduct"),
                        str(ch.entries(), "cpsiaCertNo", "compliance.children.cpsiaCertNo"),
                        integer(ch.entries(), "minAgeMonths", "compliance.children.minAgeMonths"));
            }
            Compliance.AgeRestriction age = null;
            YMap ar = map(e.get("ageRestricted"), "compliance.ageRestricted");
            if (ar != null) {
                age = new Compliance.AgeRestriction(integer(ar.entries(), "minAge", "compliance.ageRestricted.minAge"));
            }
            return new Compliance(prop65, hazmat, batteries, children, age);
        }

        private ShipRestriction shipRestriction(Y y) {
            YMap m = map(y, "shipRestriction");
            if (m == null) {
                return null;
            }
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
            Map<String, Y> e = m.entries();
            ReturnPolicy rp = null;
            YMap r = map(e.get("returnPolicy"), "offer.returnPolicy");
            if (r != null) {
                rp = new ReturnPolicy(
                        bool(r.entries(), "returnable", "offer.returnPolicy.returnable"),
                        integer(r.entries(), "returnDays", "offer.returnPolicy.returnDays"),
                        bool(r.entries(), "buyerPaysReturnShipping", "offer.returnPolicy.buyerPaysReturnShipping"));
            }
            return new Offer(
                    str(e, "itemCondition", "offer.itemCondition"),
                    str(e, "fulfillmentType", "offer.fulfillmentType"),
                    strings(e.get("deliveryModes"), "offer.deliveryModes"),
                    longValue(e, "freightTemplateId", "offer.freightTemplateId"),
                    longValue(e, "warrantyTermsId", "offer.warrantyTermsId"),
                    rp,
                    str(e, "titleSuffix", "offer.titleSuffix"));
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
                out.add(new ServiceOption(
                        longValue(m.entries(), "serviceOfferId", p + ".serviceOfferId"),
                        str(m.entries(), "mode", p + ".mode")));
            }
            return out;
        }

        // ------------------------------------------------------------ 基本类型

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
}
