package com.yuanyuan.product.application.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.CreatedVia;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.product.domain.listing.ListingDocument;
import com.yuanyuan.product.domain.listing.ListingDocument.Image;
import com.yuanyuan.product.domain.listing.ListingDocument.SpecRow;
import com.yuanyuan.product.domain.listing.ListingDocument.Variant;
import com.yuanyuan.product.domain.listing.ListingMarkdownParser;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 发品文档 → 商品模型的映射（图文渲染与净化、图片选择、合规、配送限制、创建来源）与 19 位 id 的解析。 */
class ListingConversionMappingTest {

    static String golden() throws Exception {
        try (InputStream in =
                ListingConversionMappingTest.class.getResourceAsStream("/listing/skill/examples/keyboard.md")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void descriptionIsRenderedEscapedAndSanitized() {
        String html = ListingContentRenderer.detailHtml(
                "Line with **bold** and *em*.\n\n- one\n- two\n\n<script>alert(1)</script>\n\n[x](javascript:alert(1))",
                List.of(new SpecRow("Cable <len>", "5 ft & more", 3)));
        assertThat(html)
                .contains("<strong>bold</strong>")
                .contains("<em>em</em>")
                .contains("<li>one</li>")
                .doesNotContain("<script")
                .doesNotContain("javascript:")
                .contains("<th>Cable &lt;len&gt;</th>")
                .contains("<td>5 ft &amp; more</td>");
        assertThat(ListingContentRenderer.detailHtml(null, List.of())).isEmpty();
    }

    @Test
    void mapsGoldenDocument() throws Exception {
        ListingDocument d = new ListingMarkdownParser().parse(golden()).doc();
        Variant black = d.variants().get(0);
        Variant white = d.variants().get(1);
        Map<String, String> rehosted =
                Map.of("https://acme.example.com/k1/black-front.jpg", "https://cdn.example.test/b.jpg");
        List<MediaInput> blackMedia = CatalogListingConverter.media(d, black, rehosted);
        assertThat(blackMedia).extracting(MediaInput::url).containsExactly("https://cdn.example.test/b.jpg");
        assertThat(CatalogListingConverter.media(d, white, rehosted))
                .extracting(MediaInput::url)
                .containsExactly("https://acme.example.com/k1/white-front.jpg");

        Compliance c = CatalogListingConverter.compliance(d.compliance());
        assertThat(c.batteries().type()).isEqualTo("LITHIUM_ION");
        assertThat(c.batteries().packing()).isEqualTo("IN_EQUIPMENT");
        assertThat(c.batteries().wattHours()).isEqualByComparingTo(new BigDecimal("7.4"));
        assertThat(c.hazmat().hazmat()).isFalse();
        assertThat(c.prop65().required()).isFalse();
        assertThat(c.children().childrenProduct()).isFalse();
        assertThat(c.ageRestricted()).isNull();
        assertThat(CatalogListingConverter.compliance(null)).isNull();
        assertThat(CatalogListingConverter.shipRestriction(d)).isNull();
    }

    @Test
    void shipRestrictionCarriesHazmatClass() {
        ListingDocument d = new ListingDocument(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                null,
                List.of(),
                new ListingDocument.Compliance(
                        new ListingDocument.Compliance.Prop65(true, "CANCER", List.of("Lead")),
                        new ListingDocument.Compliance.Hazmat(true, "9", "UN3481"),
                        null,
                        new ListingDocument.Compliance.Children(true, "CPC-1", 36),
                        new ListingDocument.Compliance.AgeRestriction(21)),
                new ListingDocument.ShipRestriction(Set.of("CA"), true, null),
                null,
                List.of(),
                false,
                null,
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of());
        ShipRestriction s = CatalogListingConverter.shipRestriction(d);
        assertThat(s.blockedStates()).containsExactly("CA");
        assertThat(s.noPoBox()).isTrue();
        assertThat(s.noApoFpo()).isFalse();
        assertThat(s.hazmatClass()).isEqualTo("9");
        Compliance c = CatalogListingConverter.compliance(d.compliance());
        assertThat(c.prop65().chemicals()).containsExactly("Lead");
        assertThat(c.children().cpsiaCertNo()).isEqualTo("CPC-1");
        assertThat(c.ageRestricted().minAge()).isEqualTo(21);
        assertThat(c.batteries()).isNull();
    }

    @Test
    void imagesWithoutUrlOrForOtherVariantsAreSkipped() {
        Variant v = new Variant(null, "SKU-1", null, Map.of(), null, null, null);
        ListingDocument d = new ListingDocument(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(v),
                Map.of(),
                null,
                List.of(
                        new Image(null, "up_1", "MAIN", List.of(), null, "OWN_PHOTO"),
                        new Image("https://x.test/g.png", null, "GALLERY", List.of(), "g", "OWN_PHOTO"),
                        new Image("https://x.test/m.png", null, "MAIN", List.of("SKU-1"), "m", "OWN_PHOTO"),
                        new Image("https://x.test/o.png", null, "MAIN", List.of("SKU-2"), "o", "OWN_PHOTO")),
                null,
                null,
                null,
                List.of(),
                false,
                null,
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of());
        assertThat(CatalogListingConverter.media(d, v, Map.of()))
                .extracting(MediaInput::url)
                .containsExactly("https://x.test/m.png", "https://x.test/g.png");
    }

    @Test
    void createdViaFollowsClientType() {
        assertThat(CatalogListingConverter.createdVia(ClientType.API)).isEqualTo(CreatedVia.OPEN_API);
        assertThat(CatalogListingConverter.createdVia(ClientType.MCP)).isEqualTo(CreatedVia.OPEN_API);
        assertThat(CatalogListingConverter.createdVia(ClientType.AGENT_INTERNAL))
                .isEqualTo(CreatedVia.AGENT);
        assertThat(CatalogListingConverter.createdVia(ClientType.WORKBENCH)).isEqualTo(CreatedVia.IMPORT);
    }

    @Test
    void snowflakeIdsParse() throws Exception {
        String md = golden().replace("categoryId: 1203", "categoryId: 7390012345678901234");
        assertThat(new ListingMarkdownParser().parse(md).doc().categoryId()).isEqualTo(7390012345678901234L);
        String tooBig = golden().replace("categoryId: 1203", "categoryId: 9999999999999999999");
        assertThat(new ListingMarkdownParser().parse(tooBig).doc().categoryId()).isNull();
    }
}
