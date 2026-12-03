package com.yuanyuan.product.application.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.product.api.ListingProtocolApi.ListingSpec;
import com.yuanyuan.product.api.ProductTransferApi;
import com.yuanyuan.product.api.ProductTransferApi.TransferDocument;
import com.yuanyuan.product.api.ProductTransferApi.TransferImage;
import com.yuanyuan.product.domain.listing.ListingDocument;
import com.yuanyuan.product.domain.listing.ListingMarkdownParser;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 导出文件转发品文档（C4-1c）：本站解析器能解析，属性按目标类目过滤。 */
class ListingMarkdownTest {

    private static FieldDoc field(String path, String type) {
        return new FieldDoc(path, type, false, null, List.of(), "");
    }

    private static final ListingSpec SPEC = new ListingSpec(
            false,
            "listing-md/v1",
            "etag-1",
            42L,
            "Home > Kitchen > Mugs",
            "",
            "",
            List.of(
                    field("attributes.material", "enum"),
                    field("attributes.features", "enum[]"),
                    field("attributes.capacity_oz", "number"),
                    field("variants[].variantAttrs.color", "enum")),
            "",
            "");

    private static TransferDocument doc() {
        Map<String, List<String>> attrs = new LinkedHashMap<>();
        attrs.put("material", List.of("Ceramic"));
        attrs.put("features", List.of("Dishwasher Safe", "Microwave Safe"));
        attrs.put("capacity_oz", List.of("12"));
        attrs.put("us_only_attr", List.of("x"));
        return new TransferDocument(
                ProductTransferApi.FORMAT,
                "US",
                1001L,
                Instant.parse("2026-12-03T00:00:00Z"),
                List.of("Home", "Kitchen", "Mugs"),
                "Acme \"Pro\"",
                "M-12",
                null,
                "Ceramic Mug: 12 oz",
                List.of("Holds 12 oz", " "),
                "First line\n## Not a heading\nLast line",
                List.of("1 x Mug"),
                attrs,
                Map.of("color", "Blue", "size", "L"),
                new BigDecimal("0.80"),
                null,
                List.of(
                        new TransferImage("https://img.example/a.jpg", "MAIN", null),
                        new TransferImage("https://img.example/b.jpg", "GALLERY", "Side")));
    }

    @Test
    void rendersAParsableDraftAndDropsAttributesTheTargetCategoryLacks() {
        ListingMarkdown.Result r = ListingMarkdown.render(
                doc(),
                SPEC,
                "XFER-US-1001",
                2,
                List.of(new BigDecimal("5"), new BigDecimal("4.50"), new BigDecimal("4")));

        ListingMarkdownParser.Parsed p = new ListingMarkdownParser().parse(r.markdown());
        assertThat(p.fatal()).as(p.issues().toString()).isFalse();
        ListingDocument d = p.doc();
        assertThat(d.externalRef()).isEqualTo("XFER-US-1001");
        assertThat(d.revision()).isEqualTo(2);
        assertThat(d.categoryId()).isEqualTo(42L);
        assertThat(d.brand()).isEqualTo("Acme \"Pro\"");
        assertThat(d.variants()).hasSize(1);
        ListingDocument.Variant v = d.variants().getFirst();
        assertThat(v.sellerSku()).isEqualTo("XFER-US-1001");
        assertThat(v.variantAttrs()).containsExactly(Map.entry("color", "Blue"));
        assertThat(v.weightLb()).isEqualByComparingTo("0.8");
        assertThat(v.packageDimsIn()).hasSize(3);
        assertThat(d.attributes()).containsOnlyKeys("material", "features", "capacity_oz");
        assertThat(d.attributes().get("features").values()).containsExactly("Dishwasher Safe", "Microwave Safe");
        assertThat(d.images()).hasSize(2);
        assertThat(r.droppedAttributes()).containsExactlyInAnyOrder("us_only_attr", "size");
        assertThat(r.markdown()).contains("publish: false").doesNotContain("## Not a heading");
    }

    @Test
    void fallsBackToGenericBrandAndTitleWhenSourceFieldsAreEmpty() {
        TransferDocument d = doc();
        TransferDocument bare = new TransferDocument(
                d.format(),
                null,
                7L,
                d.exportedAt(),
                List.of(),
                null,
                null,
                null,
                "Plain Mug",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of());
        ListingMarkdown.Result r = ListingMarkdown.render(bare, SPEC, "XFER-US-7", 1, null);
        ListingMarkdownParser.Parsed p = new ListingMarkdownParser().parse(r.markdown());
        assertThat(p.fatal()).as(p.issues().toString()).isFalse();
        assertThat(p.doc().brand()).isEqualTo(ListingMarkdown.GENERIC_BRAND);
        assertThat(r.markdown()).contains("## Key Features\n- Plain Mug").contains("exported from another site");
        assertThat(r.droppedAttributes()).isEmpty();
    }
}
