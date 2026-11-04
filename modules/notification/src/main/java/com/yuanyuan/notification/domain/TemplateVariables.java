package com.yuanyuan.notification.domain;

import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 模板用到的变量名：语法与 {@link TemplateRenderer} 相同（{{name}}）。 */
public final class TemplateVariables {

    private static final Pattern VAR = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.]+)\\s*}}");

    private TemplateVariables() {}

    public static Set<String> of(String... parts) {
        Set<String> out = new TreeSet<>();
        for (String part : parts) {
            if (part != null) {
                Matcher m = VAR.matcher(part);
                while (m.find()) {
                    out.add(m.group(1));
                }
            }
        }
        return out;
    }
}
