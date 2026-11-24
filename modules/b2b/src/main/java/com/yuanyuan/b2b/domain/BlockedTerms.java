package com.yuanyuan.b2b.domain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 违禁词检查：忽略大小写；纯 ASCII 词按词边界匹配，含中文等非 ASCII 字符的按包含匹配。 */
public final class BlockedTerms {

    private BlockedTerms() {}

    /** 返回命中的词（按词表顺序、去重，原样返回词表里的写法）。 */
    public static List<String> hits(List<String> terms, Collection<String> texts) {
        List<String> hit = new ArrayList<>();
        if (terms == null || texts == null) {
            return hit;
        }
        List<String> haystacks = new ArrayList<>();
        for (String t : texts) {
            if (t != null && !t.isBlank()) {
                haystacks.add(normalize(t));
            }
        }
        for (String raw : terms) {
            if (raw == null || raw.isBlank() || hit.contains(raw.strip())) {
                continue;
            }
            String term = raw.strip();
            Pattern p = matcher(normalize(term));
            for (String text : haystacks) {
                if (p.matcher(text).find()) {
                    hit.add(term);
                    break;
                }
            }
        }
        return hit;
    }

    /** 空白（含 NBSP、换行、制表）连续出现按一个空格，首尾去掉。 */
    private static String normalize(String s) {
        return s.replaceAll("[\\s\\p{Z}]+", " ").strip();
    }

    private static Pattern matcher(String term) {
        boolean ascii = term.chars().allMatch(c -> c < 128);
        String q = Pattern.quote(term.toLowerCase(Locale.ROOT));
        String regex = ascii ? "(?<![a-z0-9])" + q + "(?![a-z0-9])" : q;
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
