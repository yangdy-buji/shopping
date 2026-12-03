package com.yuanyuan.product.application.transfer;

import java.util.regex.Pattern;

/** 详情 HTML → 发品文档 Description 的纯文本（段落换行、列表项 “- ”、去标签与常见实体），导出用。 */
final class Html {

    private static final Pattern SCRIPT = Pattern.compile("(?is)<(script|style)[^>]*>.*?</\\1\\s*>");
    private static final Pattern BLOCK_END = Pattern.compile("(?i)</(p|div|h[1-6]|ul|ol|table|tr)>|<br\\s*/?>");
    private static final Pattern LI = Pattern.compile("(?i)<li[^>]*>");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");

    private Html() {}

    static String toText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        String s = SCRIPT.matcher(html).replaceAll("");
        s = BLOCK_END.matcher(s).replaceAll("\n");
        s = LI.matcher(s).replaceAll("\n- ");
        s = TAG.matcher(s).replaceAll("");
        s = s.replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&amp;", "&");
        StringBuilder out = new StringBuilder();
        for (String line : s.split("\\R")) {
            String t = line.strip();
            if (!t.isEmpty()) {
                out.append(t).append('\n');
            }
        }
        return out.toString().strip();
    }
}
