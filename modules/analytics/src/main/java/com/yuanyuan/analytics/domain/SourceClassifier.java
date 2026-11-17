package com.yuanyuan.analytics.domain;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 来源归类（引流页「来源归因」3，纯函数）：有 {@code utm_source} 用 UTM；否则按来源域名归为搜索引擎（medium organic）、社交平台（social）、
 * 其他网站（referral，source 为域名）、无来源（direct / none，is_direct）。本站域名的来源视为站内跳转（internal），不产生新触点。
 * UTM 取值去首尾空白、小写、截断到列宽；非枚举的 utm_source 原样保存（运营自定义渠道）。
 */
public final class SourceClassifier {

    public static final int SOURCE_MAX = 32;
    public static final int MEDIUM_MAX = 32;
    public static final int CAMPAIGN_MAX = 64;
    public static final int CONTENT_MAX = 64;
    public static final int HOST_MAX = 255;

    public static final String DIRECT = "direct";

    /** 搜索引擎：主机名第二级标签（google.com、google.co.uk 都是 google）→ source。 */
    private static final Map<String, String> SEARCH =
            Map.of("google", "google", "bing", "bing", "yahoo", "yahoo", "duckduckgo", "duckduckgo", "baidu", "baidu");

    /** 社交平台：注册域名 → source。 */
    private static final Map<String, String> SOCIAL = Map.ofEntries(
            Map.entry("facebook.com", "facebook"),
            Map.entry("fb.me", "facebook"),
            Map.entry("instagram.com", "instagram"),
            Map.entry("pinterest.com", "pinterest"),
            Map.entry("pin.it", "pinterest"),
            Map.entry("tiktok.com", "tiktok"),
            Map.entry("t.co", "x"),
            Map.entry("x.com", "x"),
            Map.entry("twitter.com", "x"),
            Map.entry("youtube.com", "youtube"),
            Map.entry("youtu.be", "youtube"),
            Map.entry("reddit.com", "reddit"),
            Map.entry("linkedin.com", "linkedin"),
            Map.entry("lnkd.in", "linkedin"),
            Map.entry("threads.net", "threads"),
            Map.entry("snapchat.com", "snapchat"));

    private SourceClassifier() {}

    /**
     * @param referrerHost 来源页主机名（可带端口与 www.），可空
     */
    public record Input(
            String utmSource, String utmMedium, String utmCampaign, String utmContent, String referrerHost) {}

    /**
     * @param internal 站内跳转（不记触点）
     * @param referrerHost 规范化后的来源主机（小写、去端口），可空
     */
    public record Source(
            String source,
            String medium,
            String campaign,
            String content,
            String referrerHost,
            boolean direct,
            boolean internal) {}

    /**
     * @param siteHosts 本站主机名（买家站、短链站等，小写、不含端口）；来源主机等于其一或是其子域名都视为站内
     */
    public static Source classify(Input in, Set<String> siteHosts) {
        String host = host(in.referrerHost());
        String utmSource = utm(in.utmSource(), SOURCE_MAX);
        if (utmSource != null) {
            return new Source(
                    utmSource,
                    utm(in.utmMedium(), MEDIUM_MAX),
                    utm(in.utmCampaign(), CAMPAIGN_MAX),
                    utm(in.utmContent(), CONTENT_MAX),
                    host,
                    false,
                    false);
        }
        if (host == null) {
            return new Source(DIRECT, "none", null, null, null, true, false);
        }
        if (isSite(host, siteHosts)) {
            return new Source(DIRECT, "none", null, null, host, true, true);
        }
        String registered = registeredDomain(host);
        String social = SOCIAL.get(registered);
        if (social != null) {
            return new Source(social, "social", null, null, host, false, false);
        }
        String search = SEARCH.get(secondLevelLabel(host));
        if (search != null) {
            return new Source(search, "organic", null, null, host, false, false);
        }
        return new Source(truncate(registered, SOURCE_MAX), "referral", null, null, host, false, false);
    }

    /** UTM 取值：去空白、小写、截断；空为 null。 */
    public static String utm(String v, int max) {
        if (v == null) {
            return null;
        }
        String t = v.strip().toLowerCase(Locale.ROOT);
        return t.isEmpty() ? null : truncate(t, max);
    }

    /** 规范化主机名：小写、去端口与结尾的点、去 www. / m. / l. 前缀；不像主机名的值为 null。 */
    public static String host(String raw) {
        if (raw == null) {
            return null;
        }
        String h = raw.strip().toLowerCase(Locale.ROOT);
        int colon = h.indexOf(':');
        if (colon >= 0) {
            h = h.substring(0, colon);
        }
        while (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        if (h.isEmpty() || h.length() > HOST_MAX || !h.matches("[a-z0-9.-]+")) {
            return null;
        }
        for (String prefix : new String[] {"www.", "m.", "l.", "lm."}) {
            if (h.startsWith(prefix) && h.indexOf('.', prefix.length()) > 0) {
                h = h.substring(prefix.length());
            }
        }
        return h;
    }

    static boolean isSite(String host, Set<String> siteHosts) {
        for (String s : siteHosts) {
            String site = host(s);
            if (site != null && (host.equals(site) || host.endsWith("." + site))) {
                return true;
            }
        }
        return false;
    }

    /** 粗略的注册域名：最后两段；常见二级公共后缀（co.uk、com.au 等）取最后三段。 */
    static String registeredDomain(String host) {
        String[] p = host.split("\\.");
        if (p.length <= 2) {
            return host;
        }
        String last2 = p[p.length - 2] + "." + p[p.length - 1];
        if (Set.of("co.uk", "com.au", "co.jp", "com.br", "co.nz", "com.mx", "co.in", "com.cn")
                .contains(last2)) {
            return p[p.length - 3] + "." + last2;
        }
        return last2;
    }

    /** 注册域名的第一段（google.co.uk → google）。 */
    static String secondLevelLabel(String host) {
        String r = registeredDomain(host);
        int dot = r.indexOf('.');
        return dot < 0 ? r : r.substring(0, dot);
    }

    static String truncate(String v, int max) {
        return v.length() <= max ? v : v.substring(0, max);
    }
}
