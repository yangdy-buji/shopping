package com.yuanyuan.pluginkit;

/** 渠道字段的文本处理。 */
public final class PluginText {

    private PluginText() {}

    /** 按码点截断到最多 max 个字符（不切开代理对）；null 原样返回。渠道的字段长度限制按字符计，中文与 emoji 都算一个。 */
    public static String limitCodePoints(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.codePointCount(0, s.length()) <= max ? s : s.substring(0, s.offsetByCodePoints(0, max));
    }
}
