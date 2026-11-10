package com.yuanyuan.search.domain;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 政策页模板校验（变更 iteration-5 #521）：受限 HTML + 占位符。规则与 buyer-web 的 lib/policy-template.tsx 相同，白名单是同一份
 * {@code cms/policy-template-allowlist.json}（一致性由 buyer-web 的 policy-cms.test.tsx 守住）。纯语法检查，不执行、不渲染：
 * 发布时拦住，买家端渲染失败会回退静态内容，那时显示的就是旧条款。
 */
public final class PolicyTemplateValidator {

    private static final Pattern TOKEN =
            Pattern.compile("</([a-z][a-z0-9-]*)\\s*>|<([a-z][a-z0-9-]*)((?:\\s+[a-z][a-z0-9-]*=\"[^\"<>]*\")*)\\s*>");
    private static final Pattern ATTR = Pattern.compile("\\s+([a-z][a-z0-9-]*)=\"([^\"]*)\"");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(F|legal)\\.([A-Za-z]+)}}");
    private static final Pattern ENTITY = Pattern.compile("&[^;\\s]{0,8};?");
    private static final Set<String> ENTITIES = Set.of("&amp;", "&lt;", "&gt;", "&quot;", "&#x27;", "&#39;");
    private static final Set<String> EMPTY_TAGS = Set.of("contact-email", "mailing-address");
    private static final int MAX_DEPTH = 32;

    private static final Set<String> TAGS;
    private static final Set<String> ATTRS;
    private static final Set<String> LEGAL;
    private static final Set<String> FACTS;

    static {
        try (InputStream in =
                PolicyTemplateValidator.class.getResourceAsStream("/cms/policy-template-allowlist.json")) {
            JsonNode root = JsonMapper.builder().build().readTree(in);
            TAGS = strings(root.path("tags"));
            ATTRS = strings(root.path("attributes"));
            LEGAL = strings(root.path("legal"));
            FACTS = strings(root.path("facts"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private PolicyTemplateValidator() {}

    private static Set<String> strings(JsonNode array) {
        Set<String> out = new HashSet<>();
        array.forEach(n -> out.add(n.asString()));
        return Set.copyOf(out);
    }

    public static boolean isValid(String body) {
        if (body == null) {
            return false;
        }
        Deque<Open> stack = new ArrayDeque<>();
        Matcher m = TOKEN.matcher(body);
        int at = 0;
        while (at < body.length()) {
            if (body.charAt(at) != '<') {
                int next = body.indexOf('<', at);
                int end = next < 0 ? body.length() : next;
                if (!text(body.substring(at, end))) {
                    return false;
                }
                if (!stack.isEmpty()) {
                    stack.peek().hasChildren = true;
                }
                at = end;
                continue;
            }
            m.region(at, body.length());
            if (!m.lookingAt()) {
                return false;
            }
            at = m.end();
            if (m.group(1) != null) {
                Open open = stack.poll();
                if (open == null || !open.tag.equals(m.group(1))) {
                    return false;
                }
                if (open.hasChildren && EMPTY_TAGS.contains(open.tag)) {
                    return false;
                }
                continue;
            }
            String tag = m.group(2);
            if (!TAGS.contains(tag) || stack.size() >= MAX_DEPTH || !attrs(tag, m.group(3))) {
                return false;
            }
            if (!stack.isEmpty()) {
                stack.peek().hasChildren = true;
            }
            stack.push(new Open(tag));
        }
        return stack.isEmpty();
    }

    private static boolean attrs(String tag, String raw) {
        Map<String, Boolean> seen = new java.util.HashMap<>();
        Matcher a = ATTR.matcher(raw == null ? "" : raw);
        boolean hasHref = false;
        while (a.find()) {
            String name = a.group(1);
            String value = a.group(2);
            if (!ATTRS.contains(name) || seen.put(name, true) != null || !text(value)) {
                return false;
            }
            switch (name) {
                case "subject" -> {
                    if (!EMPTY_TAGS.contains(tag)) {
                        return false;
                    }
                }
                case "tabindex" -> {
                    if (!"0".equals(value)) {
                        return false;
                    }
                }
                case "href" -> {
                    if (!"a".equals(tag) || !safeHref(value)) {
                        return false;
                    }
                    hasHref = true;
                }
                default -> {
                    // 其余属性只要求文本合法
                }
            }
        }
        return !"a".equals(tag) || hasHref;
    }

    /** 与买家端一致：站内路径、锚点、https、mailto。 */
    private static boolean safeHref(String href) {
        String h = href.toLowerCase(Locale.ROOT);
        if (h.startsWith("#")) {
            return true;
        }
        if (h.startsWith("/")) {
            return !h.startsWith("//") && !h.contains("\\");
        }
        return h.startsWith("https://") || h.startsWith("mailto:");
    }

    private static boolean text(String raw) {
        Matcher p = PLACEHOLDER.matcher(raw);
        StringBuilder rest = new StringBuilder();
        int last = 0;
        while (p.find()) {
            boolean known = "F".equals(p.group(1)) ? FACTS.contains(p.group(2)) : LEGAL.contains(p.group(2));
            if (!known) {
                return false;
            }
            rest.append(raw, last, p.start());
            last = p.end();
        }
        rest.append(raw.substring(last));
        if (rest.indexOf("{{") >= 0) {
            return false;
        }
        Matcher e = ENTITY.matcher(rest);
        while (e.find()) {
            if (!ENTITIES.contains(e.group())) {
                return false;
            }
        }
        return true;
    }

    private static final class Open {
        final String tag;
        boolean hasChildren;

        Open(String tag) {
            this.tag = tag;
        }
    }
}
