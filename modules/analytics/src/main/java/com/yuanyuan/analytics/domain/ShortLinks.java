package com.yuanyuan.analytics.domain;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 短链规则（纯函数；引流页「来源归因」1、2）：
 * <ul>
 *   <li>目标只能是本站买家站页面（防开放跳转）：协议、主机、端口都与买家站地址相同；生产买家站为 https，因此 http 目标被拒；不允许用户信息段；</li>
 *   <li>码为 6 位 Base62 随机串；访问时只接受 4–10 位字母数字（与网关 go 站点的放行规则一致）；</li>
 *   <li>跳转地址 = 目标地址 + 运营填写的 UTM（目标地址已有的同名参数优先）+ {@code utm_id=sl_<码>}。</li>
 * </ul>
 */
public final class ShortLinks {

    public static final int CODE_LENGTH = 6;
    public static final int TARGET_MAX = 1024;
    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9]{4,10}$");
    private static final char[] BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private ShortLinks() {}

    public static boolean validCode(String code) {
        return code != null && CODE.matcher(code).matches();
    }

    public static String newCode() {
        char[] c = new char[CODE_LENGTH];
        for (int i = 0; i < c.length; i++) {
            c[i] = BASE62[RANDOM.nextInt(BASE62.length)];
        }
        return new String(c);
    }

    /** 目标地址是否为本站买家站页面。 */
    public static boolean targetAllowed(String target, String buyerBaseUrl) {
        if (target == null || target.isBlank() || target.length() > TARGET_MAX || buyerBaseUrl == null) {
            return false;
        }
        URI t;
        URI base;
        try {
            t = new URI(target.strip());
            base = new URI(buyerBaseUrl.strip());
        } catch (URISyntaxException e) {
            return false;
        }
        if (!t.isAbsolute()
                || t.isOpaque()
                || t.getRawUserInfo() != null
                || t.getHost() == null
                || base.getHost() == null) {
            return false;
        }
        String scheme = lower(t.getScheme());
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            return false;
        }
        return scheme.equals(lower(base.getScheme()))
                && lower(t.getHost()).equals(lower(base.getHost()))
                && port(t) == port(base);
    }

    /** 跳转地址：目标 + UTM（目标已有的参数优先）+ utm_id=sl_码（总是覆盖为本短链）。 */
    public static String resolvedUrl(String target, Map<String, String> utm, String code) {
        URI t = URI.create(target.strip());
        Map<String, String> add = new LinkedHashMap<>();
        if (utm != null) {
            utm.forEach((k, v) -> {
                if (v != null && !v.isBlank() && !hasParam(t.getRawQuery(), k)) {
                    add.put(k, v);
                }
            });
        }
        StringBuilder q = new StringBuilder(t.getRawQuery() == null ? "" : stripParam(t.getRawQuery(), "utm_id"));
        add.forEach((k, v) -> append(q, k, v));
        append(q, "utm_id", "sl_" + code);
        StringBuilder out = new StringBuilder();
        out.append(t.getScheme()).append("://").append(t.getRawAuthority());
        out.append(t.getRawPath() == null || t.getRawPath().isEmpty() ? "/" : t.getRawPath());
        out.append('?').append(q);
        if (t.getRawFragment() != null) {
            out.append('#').append(t.getRawFragment());
        }
        return out.toString();
    }

    private static void append(StringBuilder q, String k, String v) {
        if (!q.isEmpty()) {
            q.append('&');
        }
        q.append(URLEncoder.encode(k, StandardCharsets.UTF_8))
                .append('=')
                .append(URLEncoder.encode(v, StandardCharsets.UTF_8));
    }

    private static boolean hasParam(String rawQuery, String name) {
        if (rawQuery == null) {
            return false;
        }
        for (String part : rawQuery.split("&")) {
            String k = part.contains("=") ? part.substring(0, part.indexOf('=')) : part;
            if (k.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    private static String stripParam(String rawQuery, String name) {
        StringBuilder b = new StringBuilder();
        for (String part : rawQuery.split("&")) {
            String k = part.contains("=") ? part.substring(0, part.indexOf('=')) : part;
            if (part.isEmpty() || k.equalsIgnoreCase(name)) {
                continue;
            }
            if (!b.isEmpty()) {
                b.append('&');
            }
            b.append(part);
        }
        return b.toString();
    }

    private static int port(URI u) {
        if (u.getPort() >= 0) {
            return u.getPort();
        }
        return "https".equals(lower(u.getScheme())) ? 443 : 80;
    }

    private static String lower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }
}
