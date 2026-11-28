package com.yuanyuan.product.domain.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.domain.listing.ListingCatalog.Attribute;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** GTIN、内容规则、规范生成（模板不预填事实、示例能通过校验、Schema 与校验器同口径）与类目搜索相关度。 */
class ListingSpecAndRulesTest {

    final ListingSpecGenerator specs = new ListingSpecGenerator();
    final ListingMarkdownParser parser = new ListingMarkdownParser();
    final JsonMapper json = JsonMapper.builder().build();

    /** 头戴耳机：类目要求电池，属性里有续航（用于检查示例自洽）。 */
    static final Category HEADPHONES = new Category(
            2116892519894749186L,
            "Headphones",
            "Electronics > Headphones & Audio > Headphones",
            true,
            true,
            null,
            Set.of("BATTERIES"),
            false,
            List.of(
                    new Attribute("color", "Color", "VARIANT", "SINGLE", null, false, List.of("Black", "White")),
                    new Attribute(
                            "connectivity",
                            "Connectivity",
                            "NORMAL",
                            "SINGLE",
                            null,
                            true,
                            List.of("Wired", "Bluetooth")),
                    new Attribute(
                            "battery_life_hours", "Battery life", "NORMAL", "NUMBER", "hours", false, List.of())));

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
        assertThat(ContentRules.html("<script>alert(1)</script>")).isNotEmpty();
        assertThat(ContentRules.html("Use 5 < 6 > 4 math")).isEmpty();
        assertThat(ContentRules.link("see www.example.com now")).isNotEmpty();
        assertThat(ContentRules.link("[x](http://a.b)")).isNotEmpty();
        assertThat(ContentRules.priceOrPromo("Only 19.99 USD")).isNotEmpty();
        assertThat(ContentRules.priceOrPromo("Wholesale-grade steel")).isEmpty();
        assertThat(ContentRules.prohibited("100% guaranteed")).isNotEmpty();
        assertThat(ContentRules.healthClaim("Clinically proven formula")).isNotEmpty();
        assertThat(ContentRules.healthClaim("Relieves arthritis pain")).isNotEmpty();
        assertThat(ContentRules.healthClaim(null)).isEmpty();
        assertThat(ContentRules.allCaps("USB-C HDMI Cable", null)).isEmpty();
        assertThat(ContentRules.allCaps("AMAZING Cable", null)).isNotEmpty();
    }

    @Test
    void pricesAndMoneyAmountsAreReportedInFull() {
        assertThat(ContentRules.priceOrPromo("Now $19.99 only"))
                .extracting(ContentRules.Hit::matched)
                .containsExactly("$19.99");
        assertThat(ContentRules.priceOrPromo("Costs $1,299.00 or $5"))
                .extracting(ContentRules.Hit::matched)
                .containsExactly("$1,299.00", "$5");
        assertThat(ContentRules.priceOrPromo("costs less than 2 cents per hour to run"))
                .extracting(ContentRules.Hit::matched)
                .containsExactly("2 cents");
        assertThat(ContentRules.priceOrPromo("about 5¢ a day")).hasSize(1);
        assertThat(ContentRules.priceOrPromo("100% cotton cover, 2.4 GHz wireless, 40 fl oz jar"))
                .isEmpty();
    }

    @Test
    void superlativesAndGuarantees() {
        assertThat(ContentRules.prohibited("BEST Lasko tower fan"))
                .extracting(ContentRules.Hit::matched)
                .containsExactly("BEST");
        assertThat(ContentRules.prohibited("The best desk fan for small rooms")).hasSize(1);
        assertThat(ContentRules.prohibited("#1 seller, number one choice, best-selling, guarantee"))
                .hasSize(4);
        assertThat(ContentRules.prohibited("Top-rated and risk-free, the greatest"))
                .hasSize(3);
        // 使用说明里的 best 不算
        assertThat(ContentRules.prohibited("For best results, rinse the jar. Best used with cold water."))
                .isEmpty();
    }

    @Test
    void allCapsWordsExceptAcronymsAndBrand() {
        assertThat(ContentRules.allCaps("2 POWERFUL QUIET speeds", null))
                .extracting(ContentRules.Hit::matched)
                .containsExactly("POWERFUL", "QUIET");
        assertThat(ContentRules.allCaps("BEST Lasko fan", null))
                .extracting(ContentRules.Hit::matched)
                .containsExactly("BEST");
        assertThat(ContentRules.allCaps("RGB PBT keycaps, USB-C, QWERTY, HDMI", null))
                .isEmpty();
        assertThat(ContentRules.allCaps("ASUS ROG keyboard", "ASUS")).isEmpty();
        assertThat(ContentRules.allCaps(null, null)).isEmpty();
    }

    @Test
    void etagChangesWhenTemplateChanges() {
        String before = specs.etag(TestCatalog.KEYBOARDS);
        assertThat(before).startsWith("c1203-").hasSize(18);
        Category changed = new Category(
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
        // attributes 与 variantAttrs 也有自己的行
        assertThat(spec.fields()).anyMatch(f -> f.path().equals("attributes") && f.required());
        assertThat(spec.fields())
                .anyMatch(f -> f.path().equals("variants[].variantAttrs")
                        && f.allowedValues().equals(List.of("color")));
        assertThat(spec.frontmatterJsonSchema())
                .contains("\"switch_type\":{\"enum\":[\"Tactile\",\"Linear\",\"Clicky\"]}")
                .contains("\"categoryId\":{\"type\":\"string\",\"pattern\":\"^[0-9]{1,19}$\",\"const\":\"1203\"}");
        assertThat(spec.templateMarkdown())
                .contains("categorySpecEtag: \"" + spec.etag() + "\"")
                .contains("categoryId: \"1203\"")
                .contains("## Sources");
        assertThat(spec.specMarkdown())
                .contains("| `attributes.connectivity` |")
                .contains("## Body rules")
                .contains("Capacity");
        assertThat(specs.genericSchemaResolved())
                .doesNotContain("$ATTRIBUTES$", "$ROOT_REQUIRED$", "$ID$", "$CATEGORY$");
        assertThat(parser.parse(spec.templateMarkdown()).fatal()).isFalse();
    }

    @Test
    void idsAreStringsInFieldsAndSchema() {
        List<ListingProtocolApi.FieldDoc> fields = specs.fields(HEADPHONES);
        for (String path :
                List.of("categoryId", "variants[].offerId", "offer.warrantyTermsId", "offer.freightTemplateId")) {
            assertThat(fields)
                    .filteredOn(f -> f.path().equals(path))
                    .singleElement()
                    .satisfies(f -> {
                        assertThat(f.type()).isEqualTo(ListingSpecGenerator.ID_TYPE);
                        assertThat(f.description()).contains("quoted strings");
                    });
        }
        JsonNode schema = json.readTree(specs.jsonSchema(HEADPHONES));
        assertThat(schema.at("/properties/categoryId/type").asString()).isEqualTo("string");
        assertThat(schema.at("/properties/categoryId/const").asString()).isEqualTo("2116892519894749186");
        assertThat(schema.at("/properties/offer/properties/warrantyTermsId/pattern")
                        .asString())
                .isEqualTo("^[0-9]{1,19}$");
        assertThat(schema.at("/properties/variants/items/properties/offerId/type")
                        .asString())
                .isEqualTo("string");
        // 通用 Schema 也是合法 JSON，id 为字符串
        assertThat(json.readTree(specs.genericSchemaResolved())
                        .at("/properties/categoryId/type")
                        .asString())
                .isEqualTo("string");
    }

    @Test
    void schemaRequiresWhatTheCategoryRequires() {
        JsonNode schema = json.readTree(specs.jsonSchema(HEADPHONES));
        assertThat(texts(schema.at("/required"))).contains("compliance", "attributes");
        assertThat(texts(schema.at("/properties/compliance/required"))).containsExactly("batteries");
        assertThat(texts(schema.at("/properties/attributes/required"))).containsExactly("connectivity");

        JsonNode toys = json.readTree(specs.jsonSchema(TestCatalog.TOYS));
        assertThat(texts(toys.at("/properties/compliance/required")))
                .containsExactlyInAnyOrder("prop65", "hazmat", "children");
        JsonNode towels = json.readTree(specs.jsonSchema(TestCatalog.TOWELS));
        assertThat(texts(towels.at("/required"))).contains("netContent").doesNotContain("compliance", "attributes");
    }

    static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    @Test
    void templateDoesNotPrefillFacts() {
        String template = specs.template(HEADPHONES, specs.etag(HEADPHONES));
        assertThat(template)
                .doesNotContain("type: NONE")
                .doesNotContain("required: false")
                .doesNotContain("isChildrenProduct: false")
                .doesNotContain("hazmat: NONE")
                .contains("  batteries:   # REQUIRED for this category: fill from source")
                .contains("  # prop65:")
                .contains("  # children:");
        assertThat(parser.parse(template).fatal()).isFalse();
        // 模板里类目要求的合规字段为空：没填就报 COMPLIANCE_REQUIRED
        TestCatalog catalog = new TestCatalog();
        catalog.categories.put(HEADPHONES.id(), HEADPHONES);
        ListingValidator.Validated v = new ListingValidator().validate(parser.parse(template), catalog);
        assertThat(v.issues())
                .anyMatch(i -> i.code().equals("COMPLIANCE_REQUIRED")
                        && "compliance.batteries".equals(i.location().path())
                        && i.severity() == ListingProtocolApi.IssueSeverity.ERROR);
    }

    @Test
    void generatedExamplesPassTheValidator() {
        TestCatalog catalog = new TestCatalog();
        catalog.categories.put(HEADPHONES.id(), HEADPHONES);
        for (Category c : List.of(TestCatalog.KEYBOARDS, TestCatalog.TOYS, TestCatalog.TOWELS, HEADPHONES)) {
            String example = specs.example(c, specs.etag(c));
            ListingValidator.Validated v = new ListingValidator().validate(parser.parse(example), catalog);
            assertThat(v.issues()).as(c.path() + "\n" + example).isEmpty();
            assertThat(example).startsWith("---\n# EXAMPLE ONLY").contains("categoryId: \"" + c.id() + "\"");
        }
        // 有续航属性的类目，示例不会写“无电池”
        String headphones = specs.example(HEADPHONES, specs.etag(HEADPHONES));
        assertThat(headphones)
                .contains("battery_life_hours: 10")
                .contains("type: LITHIUM_ION")
                .doesNotContain("NONE");
        // 没有合规要求的类目，示例不写任何合规事实
        assertThat(specs.example(TestCatalog.TOWELS, "e")).doesNotContain("compliance:");
    }

    /** 没有默认退货政策的类目（变更 iteration-5 #793）：规范标必填、Schema 要求、模板与示例写出、示例能通过校验，ETag 与有默认时不同。 */
    @Test
    void categoryWithoutDefaultReturnPolicyRequiresItInTheSpec() {
        Category k = TestCatalog.KEYBOARDS;
        Category noDefault = new Category(
                k.id(), k.name(), k.path(), true, true, null, k.complianceFlags(), false, k.attributes(), false);
        assertThat(specs.etag(noDefault)).isNotEqualTo(specs.etag(k));
        assertThat(specs.fields(noDefault))
                .filteredOn(f -> f.path().equals("offer.returnPolicy"))
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.required()).isTrue();
                    assertThat(f.description()).contains("no default return policy");
                });
        assertThat(specs.fields(k))
                .filteredOn(f -> f.path().equals("offer.returnPolicy"))
                .singleElement()
                .satisfies(f -> assertThat(f.required()).isFalse());
        assertThat(texts(json.readTree(specs.jsonSchema(noDefault)).at("/properties/offer/required")))
                .containsExactly("fulfillmentType", "returnPolicy");
        assertThat(texts(json.readTree(specs.jsonSchema(k)).at("/properties/offer/required")))
                .containsExactly("fulfillmentType");
        assertThat(specs.template(noDefault, "e")).contains("  returnPolicy: { returnable: <true | false>");
        assertThat(parser.parse(specs.template(noDefault, "e")).fatal()).isFalse();
        assertThat(specs.template(k, "e")).doesNotContain("returnPolicy");
        TestCatalog catalog = new TestCatalog();
        catalog.categories.put(noDefault.id(), noDefault);
        String example = specs.example(noDefault, specs.etag(noDefault));
        assertThat(example).contains("  returnPolicy: { returnable: true, returnDays: 30");
        assertThat(new ListingValidator()
                        .validate(parser.parse(example), catalog)
                        .issues())
                .as(example)
                .isEmpty();
    }

    @Test
    void netContentCategoryTemplate() {
        String template = specs.template(TestCatalog.TOWELS, specs.etag(TestCatalog.TOWELS));
        assertThat(template).contains("netContent:");
        assertThat(specs.fields(TestCatalog.TOWELS)).anyMatch(f -> f.path().equals("netContent") && f.required());
    }

    @Test
    void fieldTableEscapesPipesInEveryColumn() {
        String table = ListingSpecGenerator.fieldTable(specs.fields(TestCatalog.TOYS), true);
        for (String row : table.split("\n")) {
            // 每行恰好 7 个未转义的竖线（6 列）
            assertThat(row.replace("\\|", "").chars().filter(ch -> ch == '|').count())
                    .as(row)
                    .isEqualTo(7);
        }
        assertThat(table).contains("CANCER \\| REPRO \\| BOTH");
    }

    @Test
    void categorySearchRank() {
        assertThat(ListingCatalog.searchRank("Fans", "Home > Fans", "fan")).isZero();
        assertThat(ListingCatalog.searchRank("Fan", "Home > Fan", "Fans")).isZero();
        assertThat(ListingCatalog.searchRank("Tower Fans", "E2E Fans > Tower Fans", "fan"))
                .isEqualTo(1);
        assertThat(ListingCatalog.searchRank("Fanny Packs", "Bags > Fanny Packs", "fan"))
                .isEqualTo(2);
        assertThat(ListingCatalog.searchRank("Tower", "Fans > Tower", "fan")).isEqualTo(3);
        assertThat(ListingCatalog.searchRank("Keyboards", "Electronics > Keyboards", "fan"))
                .isEqualTo(-1);
        assertThat(ListingCatalog.searchRank("Keyboards", "Electronics > Keyboards", " "))
                .isEqualTo(3);
    }
}
