package com.yuanyuan.search.domain;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** sitemap 协议的 XML（纯函数）：urlset 与 sitemapindex；每片不超过 5 万条、50 MB 由调用方分片保证。 */
public final class SitemapXml {

    public static final int MAX_URLS_PER_FILE = 50_000;
    private static final String HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n";
    private static final String NS = "xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\"";

    private SitemapXml() {}

    /** @param lastmod 可为空（内容页、类目页没有可靠的修改时间，协议允许省略，不写假的时间） */
    public record Url(String loc, Instant lastmod) {}

    public static byte[] urlset(List<Url> urls) {
        StringBuilder sb =
                new StringBuilder(HEADER).append("<urlset ").append(NS).append(">\n");
        for (Url u : urls) {
            appendEntry(sb, "url", u);
        }
        return sb.append("</urlset>\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] index(List<Url> files) {
        StringBuilder sb =
                new StringBuilder(HEADER).append("<sitemapindex ").append(NS).append(">\n");
        for (Url u : files) {
            appendEntry(sb, "sitemap", u);
        }
        return sb.append("</sitemapindex>\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendEntry(StringBuilder sb, String tag, Url u) {
        sb.append("  <").append(tag).append("><loc>").append(escape(u.loc())).append("</loc>");
        if (u.lastmod() != null) {
            sb.append("<lastmod>")
                    .append(u.lastmod().truncatedTo(ChronoUnit.SECONDS))
                    .append("</lastmod>");
        }
        sb.append("</").append(tag).append(">\n");
    }

    static String escape(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
