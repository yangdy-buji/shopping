package com.yuanyuan.product.application.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HtmlTest {

    @Test
    void convertsBlocksAndListItemsToLinesAndUnescapesEntities() {
        String html = "<h2>Care</h2><p>Hand wash &amp; dry</p><ul><li>Cold water</li><li>No bleach</li></ul>"
                + "<script>alert(1)</script>";
        String text = Html.toText(html);
        assertThat(text)
                .contains("Care")
                .contains("Hand wash & dry")
                .contains("- Cold water")
                .contains("- No bleach");
        assertThat(text).doesNotContain("<").doesNotContain("alert");
    }

    @Test
    void blankInputGivesEmptyText() {
        assertThat(Html.toText(null)).isEmpty();
        assertThat(Html.toText("  ")).isEmpty();
    }
}
