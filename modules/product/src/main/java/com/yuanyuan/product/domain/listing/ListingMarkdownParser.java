package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.domain.listing.ListingDocument.SpecRow;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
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
    static final Pattern NUMBER_WITH_UNIT = Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\s*([A-Za-z_\" ]+)?\\s*$");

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
        ListingYamlBinder b = new ListingYamlBinder(issues, fieldLines, present);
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
        List<Section> sections = collectSections(lines, from, issues, sectionLines);
        checkSectionOrder(sections, issues, sectionLines);
        Map<String, Section> byName = new HashMap<>();
        sections.forEach(s -> byName.put(s.name(), s));
        Section d = byName.get("Description");
        return new Body(
                title(byName.get("Title"), issues),
                list(byName.get("Key Features"), issues),
                d == null ? null : String.join("\n", d.lines()).strip(),
                table(byName.get("Specifications"), issues),
                list(byName.get("In the Box"), issues),
                sources(byName.get("Sources")));
    }

    /** 按二级标题切分章节（代码围栏内的 ## 不算标题）；未知、重复章节与首个章节前的文字只报问题、内容丢弃。 */
    private static List<Section> collectSections(
            String[] lines, int from, Issues issues, Map<String, Integer> sectionLines) {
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
                current = openSection(h.group(1).trim(), i, issues, sectionLines, sections);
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
        return sections;
    }

    /** 遇到标题时开新章节；只有已知且首次出现的章节加入 sections，其余返回的章节只用来吞掉其内容。 */
    private static Section openSection(
            String raw, int i, Issues issues, Map<String, Integer> sectionLines, List<Section> sections) {
        String name = canonical(raw);
        if (name == null) {
            issues.section(
                    IssueCode.SECTION_ORDER,
                    raw,
                    i + 1,
                    "Unknown section \"%s\".".formatted(raw),
                    String.join(", ", SECTIONS));
            return new Section(raw, i + 1, new ArrayList<>(), i + 2); // 未知章节的内容丢弃
        }
        if (sectionLines.containsKey(name)) {
            issues.section(
                    IssueCode.SECTION_ORDER,
                    name,
                    i + 1,
                    "Section \"%s\" appears more than once.".formatted(name),
                    "each section once");
            return new Section(name, i + 1, new ArrayList<>(), i + 2);
        }
        sectionLines.put(name, i + 1);
        Section s = new Section(name, i + 1, new ArrayList<>(), i + 2);
        sections.add(s);
        return s;
    }

    /** 章节顺序固定（乱序报 SECTION_ORDER），必需章节缺失报 SECTION_MISSING。 */
    private static void checkSectionOrder(List<Section> sections, Issues issues, Map<String, Integer> sectionLines) {
        int last = -1;
        for (Section s : sections) {
            int idx = SECTIONS.indexOf(s.name());
            if (idx < last) {
                issues.section(
                        IssueCode.SECTION_ORDER,
                        s.name(),
                        s.headingLine(),
                        "Section \"%s\" is out of order.".formatted(s.name()),
                        String.join(", ", SECTIONS));
            }
            last = Math.max(last, idx);
        }
        for (String req : SECTIONS) {
            if (REQUIRED_SECTIONS.contains(req) && !sectionLines.containsKey(req)) {
                issues.section(
                        IssueCode.SECTION_MISSING,
                        req,
                        null,
                        "Section \"## %s\" is missing.".formatted(req),
                        "## " + req);
            }
        }
    }

    /** Title 只取一行纯文本；多行报 FIELD_TYPE 但仍取第一行。章节缺失返回 null。 */
    private static String title(Section t, Issues issues) {
        if (t == null) {
            return null;
        }
        List<String> nonBlank =
                t.lines().stream().filter(x -> !x.isBlank()).map(String::trim).toList();
        if (nonBlank.size() > 1) {
            issues.section(
                    IssueCode.FIELD_TYPE,
                    "Title",
                    t.headingLine(),
                    "Title must be a single line of plain text.",
                    "one line");
        }
        return nonBlank.isEmpty() ? "" : nonBlank.getFirst();
    }

    /** Sources 每个非空行一条，列表符号可有可无。 */
    private static List<String> sources(Section src) {
        List<String> sources = new ArrayList<>();
        if (src == null) {
            return sources;
        }
        for (String l : src.lines()) {
            if (l.isBlank()) {
                continue;
            }
            Matcher m = LIST_ITEM.matcher(l);
            sources.add(m.matches() ? m.group(1).trim() : l.trim());
        }
        return sources;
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
}
