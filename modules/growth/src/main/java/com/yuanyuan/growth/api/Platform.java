package com.yuanyuan.growth.api;

import java.util.Locale;

/** 社媒平台（引流页「各平台发布能力与限制」）；{@link #utmSource()} 为链接规范的 utm_source（小写固定枚举）。 */
public enum Platform {
    PINTEREST,
    INSTAGRAM,
    FACEBOOK,
    TIKTOK,
    X;

    public String utmSource() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** 按名字解析（忽略大小写与空白）；不认识返回 null。 */
    public static Platform parse(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return valueOf(s.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
