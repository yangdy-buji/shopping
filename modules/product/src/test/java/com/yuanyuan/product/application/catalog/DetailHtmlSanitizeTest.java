package com.yuanyuan.product.application.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DetailHtmlSanitizeTest {

    @Test
    void keepsFormattingAndDropsScriptsHandlersAndUnsafeUrls() {
        String out = ProductLibraryService.sanitize("<p onclick=\"x()\">Quiet <b>8000</b> BTU</p>"
                + "<script>alert(1)</script><img src=\"https://cdn.example/a.jpg\" onerror=\"x()\">"
                + "<a href=\"&#106;avascript:alert(1)\">bad</a><svg><script>alert(2)</script></svg>"
                + "<table><tr><td>Noise</td><td>52 dB</td></tr></table>");
        assertThat(out)
                .contains("<p>Quiet <b>8000</b> BTU</p>")
                .contains("<img src=\"https://cdn.example/a.jpg\">")
                .contains("<td>52 dB</td>")
                .doesNotContain("script")
                .doesNotContain("onclick")
                .doesNotContain("onerror")
                .doesNotContain("javascript")
                .doesNotContain("svg");
    }
}
