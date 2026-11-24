package com.yuanyuan.b2b.domain;

import java.util.regex.Pattern;

/** 对外路径片段：小写字母与数字，单个连字符分隔，最长 96。 */
public final class SlugRules {

    public static final int MAX_LENGTH = 96;
    private static final Pattern PATTERN = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");

    private SlugRules() {}

    public static boolean isValid(String slug) {
        return slug != null
                && slug.length() <= MAX_LENGTH
                && PATTERN.matcher(slug).matches();
    }
}
