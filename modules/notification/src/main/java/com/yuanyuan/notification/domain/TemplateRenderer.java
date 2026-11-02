package com.yuanyuan.notification.domain;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 模板变量替换：{{name}}；缺失的变量替换为空串，不保留占位符。 */
public final class TemplateRenderer {

    private static final Pattern VAR = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.]+)\\s*}}");

    private TemplateRenderer() {}

    public static String render(String template, Map<String, String> variables) {
        if (template == null) {
            return "";
        }
        // 模板里的字面量 \n 表示换行（迁移脚本中的模板正文）；只转换模板本身，不转换变量值（商品标题等外部输入原样输出）
        Matcher m = VAR.matcher(template.replace("\\n", "\n"));
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String v = variables.getOrDefault(m.group(1), "");
            m.appendReplacement(sb, Matcher.quoteReplacement(v));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
