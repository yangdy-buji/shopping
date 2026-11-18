package com.yuanyuan.agent.domain;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 提示词正文（仓库文件 {@code prompts/<code>/v<n>.md}）：一行 {@code === user ===} 之前是系统提示，之后是用户消息模板；没有分隔行时整篇是用户消息。
 * 变量写 {@code {{名字}}}（字母、数字、下划线、点、连字符），渲染时逐字替换，不做转义。
 */
public record PromptTemplate(String system, String user) {

    public static final String USER_MARKER = "=== user ===";
    private static final Pattern VAR = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.-]+)\\s*}}");

    public static PromptTemplate parse(String content) {
        String text = content.replace("\r\n", "\n");
        int i = text.indexOf("\n" + USER_MARKER + "\n");
        if (text.startsWith(USER_MARKER + "\n")) {
            return new PromptTemplate(
                    "", text.substring(USER_MARKER.length() + 1).strip());
        }
        if (i < 0) {
            return new PromptTemplate("", text.strip());
        }
        return new PromptTemplate(
                text.substring(0, i).strip(),
                text.substring(i + USER_MARKER.length() + 2).strip());
    }

    /** 模板里引用的变量名。 */
    public Set<String> variables() {
        Set<String> out = new LinkedHashSet<>();
        for (String part : new String[] {system, user}) {
            Matcher m = VAR.matcher(part);
            while (m.find()) {
                out.add(m.group(1));
            }
        }
        return out;
    }

    /** 渲染；缺变量抛 {@link IllegalArgumentException}（消息只有变量名）。 */
    public PromptTemplate render(Map<String, String> values) {
        for (String v : variables()) {
            if (!values.containsKey(v)) {
                throw new IllegalArgumentException("missing prompt variable " + v);
            }
        }
        return new PromptTemplate(fill(system, values), fill(user, values));
    }

    private static String fill(String text, Map<String, String> values) {
        Matcher m = VAR.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(values.get(m.group(1))));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 审计的输入哈希取这段全文（系统提示 + 分隔 + 用户消息）。 */
    public String fullText() {
        return system + "\n" + USER_MARKER + "\n" + user;
    }
}
