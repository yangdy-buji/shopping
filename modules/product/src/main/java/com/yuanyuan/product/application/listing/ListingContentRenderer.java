package com.yuanyuan.product.application.listing;

import com.yuanyuan.product.application.catalog.ProductLibraryService;
import com.yuanyuan.product.domain.listing.ListingDocument.SpecRow;
import java.util.List;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.nodes.Entities;

/**
 * 发品文档正文 → 产品图文 detailHtml：Description（Markdown）用 commonmark 渲染，原始 HTML 一律转义、链接地址按白名单净化；
 * 未对应类目属性的 Specifications 行追加为规格表；最后经产品库同一套 jsoup 白名单净化（{@link ProductLibraryService#sanitize}）。
 */
final class ListingContentRenderer {

    private static final Parser PARSER = Parser.builder().build();
    private static final HtmlRenderer HTML =
            HtmlRenderer.builder().escapeHtml(true).sanitizeUrls(true).build();

    private ListingContentRenderer() {}

    static String detailHtml(String descriptionMarkdown, List<SpecRow> specs) {
        StringBuilder html = new StringBuilder();
        if (descriptionMarkdown != null && !descriptionMarkdown.isBlank()) {
            html.append(HTML.render(PARSER.parse(descriptionMarkdown)));
        }
        if (specs != null && !specs.isEmpty()) {
            html.append("<h3>Specifications</h3><table><tbody>");
            for (SpecRow r : specs) {
                html.append("<tr><th>")
                        .append(Entities.escape(r.name()))
                        .append("</th><td>")
                        .append(Entities.escape(r.value()))
                        .append("</td></tr>");
            }
            html.append("</tbody></table>");
        }
        return ProductLibraryService.sanitize(html.toString());
    }
}
