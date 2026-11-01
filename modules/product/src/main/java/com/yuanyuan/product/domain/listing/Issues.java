package com.yuanyuan.product.domain.listing;

import com.yuanyuan.product.api.ListingProtocolApi.Issue;
import com.yuanyuan.product.api.ListingProtocolApi.IssueLocation;
import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.api.ListingProtocolApi.LocationKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 问题收集器：按字段路径或章节定位，并从解析得到的行号表补上行号。 */
public final class Issues {

    private final List<Issue> list = new ArrayList<>();
    private final Map<String, Integer> fieldLines;
    private final Map<String, Integer> sectionLines;

    public Issues(Map<String, Integer> fieldLines, Map<String, Integer> sectionLines) {
        this.fieldLines = fieldLines;
        this.sectionLines = sectionLines;
    }

    public static Issues empty() {
        return new Issues(Map.of(), Map.of());
    }

    /** 头部字段问题；行号取该路径或最近的父路径。 */
    public Issues field(IssueCode code, String path, String message, String expected) {
        return field(code, code.defaultSeverity(), path, message, expected);
    }

    public Issues field(IssueCode code, IssueSeverity severity, String path, String message, String expected) {
        list.add(new Issue(
                code.name(),
                severity,
                new IssueLocation(LocationKind.FRONTMATTER, path, null, lineOf(path)),
                message == null ? code.defaultMessage() : message,
                expected,
                code.suggestion()));
        return this;
    }

    /** 章节问题；line 为空时取章节标题行。 */
    public Issues section(IssueCode code, String section, Integer line, String message, String expected) {
        return section(code, code.defaultSeverity(), section, line, message, expected);
    }

    public Issues section(
            IssueCode code, IssueSeverity severity, String section, Integer line, String message, String expected) {
        list.add(new Issue(
                code.name(),
                severity,
                new IssueLocation(LocationKind.SECTION, null, section, line != null ? line : sectionLines.get(section)),
                message == null ? code.defaultMessage() : message,
                expected,
                code.suggestion()));
        return this;
    }

    public void addAll(List<Issue> issues) {
        list.addAll(issues);
    }

    public Integer lineOf(String path) {
        if (path == null) {
            return null;
        }
        String p = path;
        while (!p.isEmpty()) {
            Integer l = fieldLines.get(p);
            if (l != null) {
                return l;
            }
            int cut = Math.max(p.lastIndexOf('.'), p.lastIndexOf('['));
            if (cut <= 0) {
                break;
            }
            p = p.substring(0, cut);
        }
        return fieldLines.get(p);
    }

    public boolean hasErrors() {
        return list.stream().anyMatch(i -> i.severity() == IssueSeverity.ERROR);
    }

    public boolean has(IssueCode code, String path) {
        return list.stream()
                .anyMatch(i -> i.code().equals(code.name())
                        && i.location().path() != null
                        && i.location().path().equals(path));
    }

    public List<Issue> list() {
        return Collections.unmodifiableList(list);
    }
}
