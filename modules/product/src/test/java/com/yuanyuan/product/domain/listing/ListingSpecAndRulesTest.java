package com.yuanyuan.product.domain.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.ListingProtocolApi;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** GTIN、内容规则与规范生成。 */
class ListingSpecAndRulesTest {

    final ListingSpecGenerator specs = new ListingSpecGenerator();
    final ListingMarkdownParser parser = new ListingMarkdownParser();

    @Test
    void gtinCheckDigitAndNormalization() {
        assertThat(Gtin.hasValidCheckDigit("00812345678901")).isTrue();
        assertThat(Gtin.hasValidCheckDigit("012345678905")).isTrue(); // UPC-A
        assertThat(Gtin.hasValidCheckDigit("4006381333931")).isTrue(); // EAN-13
        assertThat(Gtin.hasValidCheckDigit("4006381333932")).isFalse();
        assertThat(Gtin.hasValidCheckDigit("12AB")).isFalse();
        assertThat(Gtin.normalize("012345678905")).isEqualTo("00012345678905");
    }

    @Test
    void contentRules() {
        assertThat(ContentRules.html("<script>alert(1)</script>")).isPresent();
        assertThat(ContentRules.html("Use 5 < 6 > 4 math")).isEmpty();
        assertThat(ContentRules.link("see www.example.com now")).isPresent();
        assertThat(ContentRules.link("[x](http://a.b)")).isPresent();
        assertThat(ContentRules.priceOrPromo("Only 19.99 USD")).isPresent();
        assertThat(ContentRules.priceOrPromo("Wholesale-grade steel")).isEmpty();
        assertThat(ContentRules.prohibited("100% guaranteed")).isPresent();
        assertThat(ContentRules.healthClaim("Clinically proven formula")).isPresent();
        assertThat(ContentRules.healthClaim("Relieves arthritis pain")).isPresent();
        assertThat(ContentRules.healthClaim(null)).isEmpty();
        assertThat(ContentRules.allCaps("USB-C HDMI Cable")).isEmpty();
        assertThat(ContentRules.allCaps("AMAZING Cable")).isPresent();
    }

    @Test
    void etagChangesWhenTemplateChanges() {
        String before = specs.etag(TestCatalog.KEYBOARDS);
        assertThat(before).startsWith("c1203-").hasSize(18);
        ListingCatalog.Category changed = new ListingCatalog.Category(
                1203,
                "Keyboards",
                TestCatalog.KEYBOARDS.path(),
                true,
                true,
                null,
                Set.of("BATTERIES"),
                false,
                List.of(TestCatalog.KEYBOARDS.attributes().getFirst()));
        assertThat(specs.etag(changed)).isNotEqualTo(before);
        assertThat(specs.etag(TestCatalog.KEYBOARDS)).isEqualTo(before);
    }

    @Test
    void specContainsFieldsSchemaTemplateAndExample() {
        ListingProtocolApi.ListingSpec spec = specs.spec(TestCatalog.KEYBOARDS);
        assertThat(spec.specVersion()).isEqualTo("listing-md/v1");
        assertThat(spec.fields())
                .anyMatch(f -> f.path().equals("attributes.switch_type")
                        && f.required()
                        && f.allowedValues().contains("Tactile"));
        assertThat(spec.fields()).anyMatch(f -> f.path().equals("variants[].variantAttrs.color"));
        assertThat(spec.fields()).anyMatch(f -> f.path().equals("compliance.batteries") && f.required());
        assertThat(spec.frontmatterJsonSchema())
                .contains("\"switch_type\":{\"enum\":[\"Tactile\",\"Linear\",\"Clicky\"]}")
                .contains("\"categoryId\":{\"const\":1203}");
        assertThat(spec.templateMarkdown())
                .contains("categorySpecEtag: \"" + spec.etag() + "\"")
                .contains("## Sources");
        assertThat(spec.specMarkdown())
                .contains("| `attributes.connectivity` |")
                .contains("## Body rules");
        assertThat(specs.genericSchemaResolved()).doesNotContain("$ATTRIBUTES$");

        // 示例与模板本身可以被解析（示例用可选值填充，图片默认通过）
        TestCatalog catalog = new TestCatalog();
        ListingValidator.Validated example =
                new ListingValidator().validate(parser.parse(spec.exampleMarkdown()), catalog);
        assertThat(example.issues())
                .extracting(ListingProtocolApi.Issue::code)
                .doesNotContain("MD_PARSE_ERROR", "SECTION_MISSING", "ENUM_NOT_ALLOWED");
        assertThat(parser.parse(spec.templateMarkdown()).fatal()).isFalse();
    }

    @Test
    void netContentCategoryTemplate() {
        String template = specs.template(TestCatalog.TOWELS, specs.etag(TestCatalog.TOWELS));
        assertThat(template).contains("netContent:");
        assertThat(specs.fields(TestCatalog.TOWELS)).anyMatch(f -> f.path().equals("netContent") && f.required());
    }
}
