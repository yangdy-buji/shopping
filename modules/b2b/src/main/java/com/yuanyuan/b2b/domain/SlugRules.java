package com.yuanyuan.b2b.domain;

import java.util.regex.Pattern;

/** 对外路径片段：小写字母与数字，单个连字符分隔，最长 96。 */
public final class SlugRules {

    public static final int MAX_LENGTH = 96;
    private static final Pattern PATTERN = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");

    private SlugRules() {}

    public static boolean isValid(String slug) {
        return isValid(slug, MAX_LENGTH);
    }

    /** 按列宽限制长度（如类目 slug 列是 VARCHAR(64)）。 */
    public static boolean isValid(String slug, int maxLen) {
        return slug != null && slug.length() <= maxLen && PATTERN.matcher(slug).matches();
    }
}
