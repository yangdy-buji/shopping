package com.yuanyuan.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class SitemapXmlTest {

    @Test
    void rendersUrlsetWithEscapedLocAndOptionalLastmod() {
        String xml = new String(
                SitemapXml.urlset(List.of(
                        new SitemapXml.Url("https://www.x.com/p/a&b-1", Instant.parse("2026-11-04T01:02:03.456Z")),
                        new SitemapXml.Url("https://www.x.com/policies/terms", null))),
                StandardCharsets.UTF_8);
        assertThat(xml)
                .startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                .contains("xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\"")
                .contains("<loc>https://www.x.com/p/a&amp;b-1</loc><lastmod>2026-11-04T01:02:03Z</lastmod>")
                .contains("<loc>https://www.x.com/policies/terms</loc></url>");
    }

    @Test
    void rendersIndex() {
        String xml = new String(
                SitemapXml.index(List.of(new SitemapXml.Url("https://www.x.com/sitemap-products-1.xml", null))),
                StandardCharsets.UTF_8);
        assertThat(xml)
                .contains("<sitemapindex")
                .contains("<sitemap><loc>https://www.x.com/sitemap-products-1.xml</loc></sitemap>");
    }
}
