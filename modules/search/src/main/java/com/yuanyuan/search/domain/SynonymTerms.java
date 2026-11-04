package com.yuanyuan.search.domain;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 同义词组的校验与规范化（纯函数）：一组等价词，逗号分隔，存为 "a, b"。写入分析器 synonym_graph 的 synonyms，
 * 语法字符（=>、#、换行）会改变含义或破坏建索引，一律拒绝。
 */
public final class SynonymTerms {

    public static final int MAX_TERM_LENGTH = 64;
    public static final int MAX_TERMS = 20;
    public static final int MAX_TOTAL_LENGTH = 512;
    private static final Pattern TERM = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} '&.\\-]*");

    private SynonymTerms() {}

    /** @return 规范化后的 "a, b"；不合法（少于两个不同词、含语法字符、过长）为空 */
    public static Optional<String> canonical(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        Set<String> terms = new LinkedHashSet<>();
        for (String part : raw.split(",", -1)) {
            if (part.contains("\n") || part.contains("\r")) {
                return Optional.empty();
            }
            String t = SearchTerms.normalize(part);
            if (t.isEmpty() || t.length() > MAX_TERM_LENGTH || !TERM.matcher(t).matches()) {
                return Optional.empty();
            }
            terms.add(t);
        }
        if (terms.size() < 2 || terms.size() > MAX_TERMS) {
            return Optional.empty();
        }
        String joined = String.join(", ", List.copyOf(terms));
        return joined.length() > MAX_TOTAL_LENGTH ? Optional.empty() : Optional.of(joined);
    }
}
