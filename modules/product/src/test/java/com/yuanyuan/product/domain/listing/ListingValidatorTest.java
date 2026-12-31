package com.yuanyuan.product.domain.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.ListingProtocolApi.Issue;
import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.api.ListingProtocolApi.LocationKind;
import com.yuanyuan.product.domain.listing.ListingCatalog.Category;
import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** listing-md/v1 解析与校验：黄金样例与每个同步问题代码至少一个用例（定位到字段路径 / 章节与行号）。 */
class ListingValidatorTest {

    static final String GOLDEN = golden();

    TestCatalog catalog;
    final ListingMarkdownParser parser = new ListingMarkdownParser();
    final ListingValidator validator = new ListingValidator();

    @BeforeEach
    void setUp() {
        catalog = new TestCatalog();
    }

    static String golden() {
        try (InputStream in = ListingValidatorTest.class.getResourceAsStream("/listing/golden-keyboard.md")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 黄金样例，ETag 换成当前值。 */
    String doc() {
        return GOLDEN.replace("c1203-0000", catalog.specs.etag(TestCatalog.KEYBOARDS));
    }

    ListingValidator.Validated validate(String md) {
        return validator.validate(parser.parse(md), catalog);
    }

    static Issue issue(ListingValidator.Validated v, String code) {
        return v.issues().stream()
                .filter(i -> i.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + code + " in " + v.issues()));
    }

    static List<String> codes(ListingValidator.Validated v) {
        return v.issues().stream().map(Issue::code).toList();
    }

    // ------------------------------------------------------------------ 黄金样例

    @Test
    void goldenExamplePassesWithoutIssuesAndIsNormalized() {
        ListingValidator.Validated v = validate(doc());
        assertThat(v.issues()).isEmpty();
        assertThat(v.passed()).isTrue();
        ListingDocument d = v.doc();
        assertThat(d.externalRef()).isEqualTo("ACME-K1");
        assertThat(d.revision()).isEqualTo(1);
        assertThat(d.categoryId()).isEqualTo(1203L);
        assertThat(d.variants()).hasSize(2);
        assertThat(d.variants().get(0).gtin()).isEqualTo("00812345678901");
        assertThat(d.variants().get(0).variantAttrs()).containsEntry("color", "Black");
        assertThat(d.variants().get(0).weightLb()).isEqualByComparingTo("1.16");
        assertThat(d.variants().get(0).packageDimsIn()).hasSize(3);
        assertThat(d.variants().get(1).handlingDays()).isNull();
        assertThat(d.attributes().get("connectivity").values()).containsExactly("Bluetooth", "USB-C");
        assertThat(d.compliance().batteries().packing()).isEqualTo("IN_EQUIPMENT");
        assertThat(d.compliance().batteries().wattHours()).isEqualByComparingTo("7.4");
        assertThat(d.compliance().hazmat().hazmat()).isFalse();
        assertThat(d.compliance().children().childrenProduct()).isFalse();
        assertThat(d.offer().itemCondition()).isEqualTo("NEW");
        assertThat(d.offer().deliveryModes()).containsExactly("PLATFORM");
        assertThat(d.title()).startsWith("Acme K1 Wireless");
        assertThat(d.keyFeatures()).hasSize(3);
        assertThat(d.description()).contains("Tactile switches");
        assertThat(d.inTheBox()).containsExactly("Keyboard", "USB-C cable");
        assertThat(d.sources()).hasSize(2);
        // “Cable” 行对应文本属性 cable，并入 attributes；“Battery” 留在规格表
        assertThat(d.attributes().get("cable").values()).containsExactly("USB-C to USB-A, 5 ft");
        assertThat(d.specifications()).extracting(ListingDocument.SpecRow::name).containsExactly("Battery");
        assertThat(d.images().getFirst().variantSkus()).containsExactly("ACME-K1-BLK");
    }

    @Test
    void voucherOfferNeedsAValidFulfillmentConfig() {
        String voucher = doc().replace("  fulfillmentType: PHYSICAL\n", "  fulfillmentType: VOUCHER\n");
        ListingValidator.Validated missing = validate(voucher);
        Issue i = issue(missing, "FIELD_REQUIRED");
        assertThat(i.location().path()).isEqualTo("offer.fulfillmentConfig");
        ListingValidator.Validated ok = validate(voucher.replace(
                "  deliveryModes: [PLATFORM]\n",
                "  deliveryModes: [PLATFORM]\n  fulfillmentConfig: { totalUses: 4, validDays: 30, allStores: true,"
                        + " refundPolicy: EXPIRE_AUTO_REFUND }\n"));
        assertThat(ok.issues())
                .noneMatch(
                        x -> x.location().path() != null && x.location().path().startsWith("offer.fulfillmentConfig"));
        assertThat(ok.doc().offer().fulfillmentConfig())
                .containsEntry("totalUses", 4L)
                .containsEntry("allStores", true);
        ListingValidator.Validated bad = validate(voucher.replace(
                "  deliveryModes: [PLATFORM]\n",
                "  deliveryModes: [PLATFORM]\n  fulfillmentConfig: { totalUses: 0 }\n"));
        assertThat(bad.issues())
                .extracting(x -> x.location().path())
                .contains("offer.fulfillmentConfig.totalUses", "offer.fulfillmentConfig.validDays");
        // 实物忽略履约配置
        assertThat(validate(doc().replace(
                                        "  deliveryModes: [PLATFORM]\n",
                                        "  deliveryModes: [PLATFORM]\n  fulfillmentConfig: { a: 1 }\n"))
                        .doc()
                        .offer()
                        .fulfillmentConfig())
                .isNull();
    }

    @Test
    void staleEtagIsOnlyAWarning() {
        ListingValidator.Validated v = validate(GOLDEN);
        assertThat(v.passed()).isTrue();
        Issue i = issue(v, "SPEC_VERSION_STALE");
        assertThat(i.severity()).isEqualTo(IssueSeverity.WARNING);
        assertThat(i.location().path()).isEqualTo("categorySpecEtag");
        assertThat(i.location().line()).isEqualTo(3);
        assertThat(i.expected()).isEqualTo(catalog.specs.etag(TestCatalog.KEYBOARDS));
    }

    // ------------------------------------------------------------------ 结构

    @Nested
    class Structure {
        @Test
        void missingFrontMatter() {
            ListingValidator.Validated v = validate("## Title\nNo front matter\n");
            assertThat(codes(v)).containsExactly("MD_PARSE_ERROR");
            assertThat(v.doc()).isNull();
            assertThat(v.issues().getFirst().location().line()).isEqualTo(1);
        }

        @Test
        void unclosedFrontMatter() {
            assertThat(codes(validate("---\nspecVersion: listing-md/v1\n## Title\n")))
                    .containsExactly("MD_PARSE_ERROR");
        }

        @Test
        void invalidYamlReportsLine() {
            ListingValidator.Validated v =
                    validate("---\nspecVersion: listing-md/v1\nvariants: [a, b\nbrand: x\n---\n## Title\nT\n");
            Issue i = issue(v, "MD_PARSE_ERROR");
            assertThat(i.location().line()).isNotNull().isGreaterThanOrEqualTo(3);
        }

        @Test
        void frontMatterMustBeAMapping() {
            assertThat(codes(validate("---\n- a\n- b\n---\n"))).containsExactly("MD_PARSE_ERROR");
        }

        @Test
        void missingSection() {
            String md = doc().replaceAll("(?s)## Sources\n.*", "");
            Issue i = issue(validate(md), "SECTION_MISSING");
            assertThat(i.location().kind()).isEqualTo(LocationKind.SECTION);
            assertThat(i.location().section()).isEqualTo("Sources");
        }

        @Test
        void sectionsOutOfOrderUnknownAndDuplicated() {
            String md = doc().replace("## Key Features", "## Notes\nfree text\n\n## Key Features")
                    .replace("## In the Box", "## Title\nAgain\n\n## In the Box");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues())
                    .filteredOn(i -> i.code().equals("SECTION_ORDER"))
                    .hasSize(2);
            String swapped = doc().replace("## Description", "## DescriptionX")
                    .replace("## Specifications", "## Description")
                    .replace("## DescriptionX", "## Specifications");
            Issue order = issue(validate(swapped), "SECTION_ORDER");
            assertThat(order.message()).contains("out of order");
        }

        @Test
        void textBeforeFirstSectionIsAWarning() {
            String md = doc().replace("---\n## Title", "---\nstray text\n## Title");
            Issue i = issue(validate(md), "SECTION_ORDER");
            assertThat(i.severity()).isEqualTo(IssueSeverity.WARNING);
        }

        @Test
        void keyFeaturesMustBeAList() {
            String md = doc().replace("- Full-size layout with dedicated media keys", "Full-size layout");
            Issue i = issue(validate(md), "FIELD_TYPE");
            assertThat(i.location().section()).isEqualTo("Key Features");
            assertThat(i.location().line()).isEqualTo(52);
        }
    }

    // ------------------------------------------------------------------ 头部字段

    @Nested
    class Fields {
        @Test
        void requiredFieldsAreReportedWithPath() {
            String md = doc().replace("brand: Acme\n", "")
                    .replace("    gtin: \"00812345678918\"\n", "")
                    .replace("  - sellerSku: ACME-K1-WHT\n", "  - sellerSku:\n");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues())
                    .filteredOn(i -> i.code().equals("FIELD_REQUIRED"))
                    .extracting(i -> i.location().path())
                    .contains("brand", "variants[1].sellerSku");
        }

        @Test
        void requiredAttributeAndOffer() {
            String md = doc().replace("  switch_type: Tactile\n", "").replaceAll("(?s)offer:\n.*?publish:", "publish:");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues())
                    .filteredOn(i -> i.code().equals("FIELD_REQUIRED"))
                    .extracting(i -> i.location().path())
                    .contains("attributes.switch_type", "offer");
        }

        @Test
        void unquotedGtinAndWrongTypes() {
            String md = doc().replace("gtin: \"00812345678901\"", "gtin: 812345678901")
                    .replace("revision: 1", "revision: first")
                    .replace(
                            "packageDimsIn: [17.5, 6.2, 2.1]\n    handlingDays: 1",
                            "packageDimsIn: [17.5, 6.2]\n    handlingDays: 1");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues())
                    .filteredOn(i -> i.code().equals("FIELD_TYPE"))
                    .extracting(i -> i.location().path())
                    .contains("variants[0].gtin", "revision", "variants[0].packageDimsIn");
            Issue gtin = v.issues().stream()
                    .filter(i -> "variants[0].gtin".equals(i.location().path()))
                    .findFirst()
                    .orElseThrow();
            assertThat(gtin.location().line()).isEqualTo(11);
            assertThat(gtin.message()).contains("quoted");
        }

        /** 写错位置或写错名的嵌套字段（如把 serviceOptions 写进 offer）给 WARNING，不阻断（变更 iteration-5 #793）。 */
        @Test
        void unknownNestedFieldsAreWarnings() {
            String md = doc().replace(
                            "  deliveryModes: [PLATFORM]\n",
                            "  deliveryModes: [PLATFORM]\n  serviceOptions: [{ offerId: \"88\", mode: OPTIONAL }]\n")
                    .replace(
                            "    source: MANUFACTURER\n  - url:",
                            "    source: MANUFACTURER\n    colour: Black\n  - url:")
                    .replace("hazmat: NONE\n", "hazmat: NONE\n  warnings: none\n")
                    .replace("handlingDays: 1\n", "handlingDays: 1\n    handlingTime: 1\n");
            ListingValidator.Validated v = validate(md);
            assertThat(v.passed()).isTrue();
            assertThat(v.issues())
                    .allSatisfy(i -> {
                        assertThat(i.code()).isEqualTo("FIELD_TYPE");
                        assertThat(i.severity()).isEqualTo(IssueSeverity.WARNING);
                    })
                    .extracting(i -> i.location().path())
                    .containsExactlyInAnyOrder(
                            "variants[0].handlingTime",
                            "images[0].colour",
                            "compliance.warnings",
                            "offer.serviceOptions");
            Issue offer = v.issues().stream()
                    .filter(i -> "offer.serviceOptions".equals(i.location().path()))
                    .findFirst()
                    .orElseThrow();
            assertThat(offer.message()).isEqualTo("Unknown field \"offer.serviceOptions\" is ignored.");
            assertThat(offer.expected()).contains("fulfillmentType", "returnPolicy");
            assertThat(offer.location().line()).isNotNull();
            // 自由键的映射不查：attributes、variantAttrs、fulfillmentConfig 的任意键都不报
            assertThat(validate(doc()).issues()).isEmpty();
        }

        /** 类目没有默认退货政策时，不写 offer.returnPolicy 在校验阶段就报 FIELD_REQUIRED（与提交同一判定，变更 iteration-5 #793）。 */
        @Test
        void returnPolicyIsRequiredWhenTheCategoryHasNoDefault() {
            Category k = TestCatalog.KEYBOARDS;
            Category noDefault = new Category(
                    k.id(), k.name(), k.path(), true, true, null, k.complianceFlags(), false, k.attributes(), false);
            catalog.categories.put(noDefault.id(), noDefault);
            String md = GOLDEN.replace("c1203-0000", catalog.specs.etag(noDefault));
            ListingValidator.Validated v = validate(md);
            assertThat(v.passed()).isFalse();
            Issue i = issue(v, "FIELD_REQUIRED");
            assertThat(i.location().path()).isEqualTo("offer.returnPolicy");
            assertThat(i.severity()).isEqualTo(IssueSeverity.ERROR);
            assertThat(i.message()).contains("no default return policy");
            assertThat(i.location().line()).isNotNull();
            ListingValidator.Validated ok = validate(md.replace(
                    "  deliveryModes: [PLATFORM]\n",
                    "  deliveryModes: [PLATFORM]\n  returnPolicy: { returnable: false }\n"));
            assertThat(ok.issues()).isEmpty();
            // 类目有默认时不写也通过：见 goldenExamplePassesWithoutIssuesAndIsNormalized
        }

        /** 中国站：不支持七天无理由须写法定理由，支持的不少于七天（cn-#167）。 */
        @Test
        void chinaSiteNeedsALegalReasonToRefuseReturns() {
            try (var site = org.mockito.Mockito.mockStatic(
                    com.yuanyuan.common.site.SiteContext.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
                site.when(com.yuanyuan.common.site.SiteContext::chinaSite).thenReturn(true);
                Category k = TestCatalog.KEYBOARDS;
                Category noDefault = new Category(
                        k.id(),
                        k.name(),
                        k.path(),
                        true,
                        true,
                        null,
                        k.complianceFlags(),
                        false,
                        k.attributes(),
                        false);
                catalog.categories.put(noDefault.id(), noDefault);
                java.util.function.Function<String, ListingValidator.Validated> with =
                        policy -> validate(GOLDEN.replace("c1203-0000", catalog.specs.etag(noDefault))
                                .replace(
                                        "  deliveryModes: [PLATFORM]\n",
                                        "  deliveryModes: [PLATFORM]\n  returnPolicy: { " + policy + " }\n"));
                assertThat(issue(with.apply("returnable: false"), "FIELD_REQUIRED")
                                .location()
                                .path())
                        .isEqualTo("offer.returnPolicy.exemptReason");
                assertThat(issue(with.apply("returnable: false, exemptReason: ON_SALE"), "ENUM_NOT_ALLOWED")
                                .location()
                                .path())
                        .isEqualTo("offer.returnPolicy.exemptReason");
                assertThat(issue(with.apply("returnable: true, returnDays: 3"), "FIELD_TYPE")
                                .location()
                                .path())
                        .isEqualTo("offer.returnPolicy.returnDays");
                assertThat(with.apply("returnable: false, exemptReason: CUSTOM_MADE")
                                .issues())
                        .isEmpty();
                assertThat(with.apply("returnable: true, returnDays: 7").issues())
                        .isEmpty();
                assertThat(catalog.specs.jsonSchema(noDefault)).contains("exemptReason");
            }
        }

        @Test
        void unknownTopLevelFieldIsAWarning() {
            Issue i = issue(validate(doc().replace("publish: false", "publish: false\nprice: 19.99")), "FIELD_TYPE");
            assertThat(i.severity()).isEqualTo(IssueSeverity.WARNING);
            assertThat(i.location().path()).isEqualTo("price");
        }

        @Test
        void enumNotAllowed() {
            String md = doc().replace("switch_type: Tactile", "switch_type: Silent")
                    .replace("variantAttrs: { color: White }", "variantAttrs: { color: Pink }")
                    .replace("role: GALLERY", "role: SIDE")
                    .replace("deliveryModes: [PLATFORM]", "deliveryModes: [DRONE]")
                    .replace("connectivity: [Bluetooth, USB-C]", "connectivity: [Bluetooth, USB-C]\n  weight: 3");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues())
                    .filteredOn(i -> i.code().equals("ENUM_NOT_ALLOWED"))
                    .extracting(i -> i.location().path())
                    .contains(
                            "attributes.switch_type",
                            "variants[1].variantAttrs.color",
                            "images[1].role",
                            "offer.deliveryModes",
                            "attributes.weight");
            Issue sw = v.issues().stream()
                    .filter(i -> "attributes.switch_type".equals(i.location().path()))
                    .findFirst()
                    .orElseThrow();
            assertThat(sw.expected()).contains("Tactile").contains("Clicky");
            assertThat(sw.location().line()).isEqualTo(24); // 上方插入了一行 weight
        }

        @Test
        void specVersionAndCategoryExistence() {
            ListingValidator.Validated v =
                    validate(doc().replace("specVersion: listing-md/v1", "specVersion: listing-md/v2"));
            assertThat(issue(v, "ENUM_NOT_ALLOWED").location().path()).isEqualTo("specVersion");
            ListingValidator.Validated missing = validate(doc().replace("categoryId: 1203", "categoryId: 777"));
            assertThat(issue(missing, "ENUM_NOT_ALLOWED").location().path()).isEqualTo("categoryId");
            ListingValidator.Validated disabled = validate(doc().replace("categoryId: 1203", "categoryId: 99"));
            assertThat(issue(disabled, "ENUM_NOT_ALLOWED").location().path()).isEqualTo("categoryId");
        }

        @Test
        void unitInvalid() {
            String md = doc().replace(
                            "weightLb: 1.16\n    packageDimsIn: [17.5, 6.2, 2.1]\n    handlingDays: 1",
                            "weightLb: \"0.5 kg\"\n    packageDimsIn: [17.5, 6.2, 2.1]\n    handlingDays: 1")
                    .replace("layout: Full-size", "layout: Full-size\n  battery_life: \"40 days\"");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues())
                    .filteredOn(i -> i.code().equals("UNIT_INVALID"))
                    .extracting(i -> i.location().path())
                    .contains("variants[0].weightLb", "attributes.battery_life");
        }

        @Test
        void numbersWithAllowedUnitsAreAccepted() {
            String md = doc().replace(
                            "weightLb: 1.16\n    packageDimsIn: [17.5, 6.2, 2.1]\n    handlingDays: 1",
                            "weightLb: \"1.16 lb\"\n    packageDimsIn: [\"17.5 in\", 6.2, 2.1]\n    handlingDays: 1")
                    .replace("layout: Full-size", "layout: Full-size\n  battery_life: \"40 hours\"");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues()).isEmpty();
            assertThat(v.doc().attributes().get("battery_life").number()).isEqualByComparingTo(new BigDecimal("40"));
        }

        @Test
        void netContentUnitAndRequirement() {
            String towels = doc().replace("categoryId: 1203", "categoryId: 5001")
                    .replace(
                            "categorySpecEtag: \"" + catalog.specs.etag(TestCatalog.KEYBOARDS) + "\"",
                            "categorySpecEtag: \"" + catalog.specs.etag(TestCatalog.TOWELS) + "\"")
                    .replaceAll("(?s)attributes:\n.*?images:", "images:")
                    .replace("variantAttrs: { color: Black }", "variantAttrs: {}")
                    .replace("variantAttrs: { color: White }", "variantAttrs: {}");
            ListingValidator.Validated v = validate(towels);
            assertThat(issue(v, "FIELD_REQUIRED").location().path()).isEqualTo("netContent");
            ListingValidator.Validated bad =
                    validate(towels.replace("publish: false", "netContent: { value: 6, unit: ROLLS }\npublish: false"));
            assertThat(issue(bad, "UNIT_INVALID").location().path()).isEqualTo("netContent.unit");
        }
    }

    // ------------------------------------------------------------------ 类目

    @Nested
    class Categories {
        @Test
        void categoryNotLeaf() {
            Issue i = issue(validate(doc().replace("categoryId: 1203", "categoryId: 12")), "CATEGORY_NOT_LEAF");
            assertThat(i.location().path()).isEqualTo("categoryId");
            assertThat(i.location().line()).isEqualTo(6);
        }

        @Test
        void phase1RestrictedCategory() {
            Issue i = issue(
                    validate(doc().replace("categoryId: 1203", "categoryId: 3001")), "PHASE1_CATEGORY_NOT_ALLOWED");
            assertThat(i.location().path()).isEqualTo("categoryId");
            assertThat(i.message()).contains("FOOD");
        }
    }

    // ------------------------------------------------------------------ 变体、GTIN、SKU

    @Nested
    class Variants {
        @Test
        void gtinChecksum() {
            Issue i = issue(validate(doc().replace("00812345678918", "00812345678919")), "GTIN_CHECKSUM_INVALID");
            assertThat(i.location().path()).isEqualTo("variants[1].gtin");
            assertThat(i.location().line()).isEqualTo(17); // 与设计示例一致
            assertThat(issue(validate(doc().replace("00812345678918", "12345")), "GTIN_CHECKSUM_INVALID"))
                    .isNotNull();
        }

        @Test
        void upcIsNormalizedTo14Digits() {
            ListingValidator.Validated v = validate(doc().replace("\"00812345678901\"", "\"812345678901\""));
            assertThat(v.passed()).isTrue();
            assertThat(v.doc().variants().getFirst().gtin()).isEqualTo("00812345678901");
        }

        @Test
        void gtinInUseByAnotherVariantOrFamilyOrRepeated() {
            catalog.gtins.put("00812345678901", new ListingCatalog.GtinMapping(501, 50, 7L, Map.of("color", "Blue")));
            Issue i = issue(validate(doc()), "GTIN_IN_USE");
            assertThat(i.location().path()).isEqualTo("variants[0].gtin");

            catalog.gtins.put("00812345678901", new ListingCatalog.GtinMapping(501, 50, 7L, Map.of("color", "Black")));
            catalog.gtins.put("00812345678918", new ListingCatalog.GtinMapping(601, 60, 7L, Map.of("color", "White")));
            Issue family = issue(validate(doc()), "GTIN_IN_USE");
            assertThat(family.location().path()).isEqualTo("variants[1].gtin");
            assertThat(family.message()).contains("different product family");

            catalog.gtins.clear();
            assertThat(issue(validate(doc().replace("00812345678918", "00812345678901")), "GTIN_IN_USE")
                            .location()
                            .path())
                    .isEqualTo("variants[1].gtin");
        }

        @Test
        void matchingGtinIsNotAnError() {
            catalog.gtins.put("00812345678901", new ListingCatalog.GtinMapping(501, 50, 7L, Map.of("color", "Black")));
            catalog.gtins.put("00812345678918", new ListingCatalog.GtinMapping(502, 50, 7L, Map.of("color", "White")));
            assertThat(validate(doc()).issues()).isEmpty();
        }

        @Test
        void variantDuplicateAndMissingDimension() {
            ListingValidator.Validated v = validate(doc().replace("color: White", "color: Black"));
            assertThat(issue(v, "VARIANT_DUPLICATE").location().path()).isEqualTo("variants[1].variantAttrs");
            ListingValidator.Validated missing =
                    validate(doc().replace("variantAttrs: { color: White }", "variantAttrs: {}"));
            assertThat(issue(missing, "FIELD_REQUIRED").location().path()).isEqualTo("variants[1].variantAttrs.color");
        }

        @Test
        void skuConflicts() {
            ListingValidator.Validated repeated = validate(doc().replace("ACME-K1-WHT", "ACME-K1-BLK"));
            assertThat(issue(repeated, "SKU_CONFLICT").location().path()).isEqualTo("variants[1].sellerSku");

            catalog.skuRefs.put("ACME-K1-BLK", "OTHER-REF");
            Issue other = issue(validate(doc()), "SKU_CONFLICT");
            assertThat(other.message()).contains("OTHER-REF");

            catalog.skuRefs.clear();
            catalog.offers.put("ACME-K1-WHT", new ListingCatalog.SkuOwner(9001, null, null));
            assertThat(issue(validate(doc()), "SKU_CONFLICT").location().path()).isEqualTo("variants[1].sellerSku");
            // 带上该 offerId 表示修改已有商品，不冲突
            String withOffer =
                    doc().replace("  - sellerSku: ACME-K1-WHT", "  - sellerSku: ACME-K1-WHT\n    offerId: 9001");
            assertThat(codes(validate(withOffer))).doesNotContain("SKU_CONFLICT");
            // 同一 externalRef 的上一版生成的 sku 不冲突
            catalog.skuRefs.put("ACME-K1-WHT", "ACME-K1");
            assertThat(codes(validate(doc()))).doesNotContain("SKU_CONFLICT");
        }

        @Test
        void physicalVariantsNeedWeightAndDimensions() {
            String md = doc().replace(
                            "  - sellerSku: ACME-K1-WHT\n    gtin: \"00812345678918\"\n    variantAttrs: { color: White }\n    weightLb: 1.16\n",
                            "  - sellerSku: ACME-K1-WHT\n    gtin: \"00812345678918\"\n    variantAttrs: { color: White }\n    weightLb: -1\n    handlingDays: 45\n");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues())
                    .extracting(i -> i.location().path())
                    .contains("variants[1].weightLb", "variants[1].handlingDays");
        }
    }

    // ------------------------------------------------------------------ 图片

    @Nested
    class Images {
        @Test
        void imageFetchSizeAndBackground() {
            catalog.images.put("https://acme.example.com/k1/black-front.jpg", ImageCheck.ok(1600, 1600, 0.4));
            catalog.images.put("https://acme.example.com/k1/white-front.jpg", ImageCheck.ok(800, 600, 0.1));
            ListingValidator.Validated v = validate(doc());
            assertThat(issue(v, "IMAGE_MAIN_BACKGROUND").location().path()).isEqualTo("images[0].url");
            assertThat(issue(v, "IMAGE_TOO_SMALL").location().path()).isEqualTo("images[1].url");
            assertThat(codes(v)).containsOnlyOnce("IMAGE_MAIN_BACKGROUND"); // GALLERY 不要求白底

            catalog.images.put("https://acme.example.com/k1/white-front.jpg", ImageCheck.failed("HTTP 404"));
            Issue failed = issue(validate(doc()), "IMAGE_FETCH_FAILED");
            assertThat(failed.message()).contains("HTTP 404");
            assertThat(failed.location().line()).isEqualTo(31);
        }

        @Test
        void productTouchingTheEdgeIsOnlyAWarning() {
            // 四角是白的、边缘白色比例不足：主体贴边，不是背景问题
            catalog.images.put("https://acme.example.com/k1/black-front.jpg", ImageCheck.ok(1600, 1600, 0.6, 4));
            ListingValidator.Validated v = validate(doc());
            Issue edge = issue(v, "IMAGE_MAIN_BACKGROUND");
            assertThat(edge.severity()).isEqualTo(IssueSeverity.WARNING);
            assertThat(edge.message()).contains("touches").contains("60%").doesNotContain("not pure white");
            assertThat(edge.expected()).contains("white margin");
            assertThat(v.passed()).isTrue();
            // 四角不白：背景不是纯白（ERROR）
            catalog.images.put("https://acme.example.com/k1/black-front.jpg", ImageCheck.ok(1600, 1600, 0.6, 1));
            Issue bg = issue(validate(doc()), "IMAGE_MAIN_BACKGROUND");
            assertThat(bg.severity()).isEqualTo(IssueSeverity.ERROR);
            assertThat(bg.message()).contains("not pure white");
        }

        @Test
        void imagesBeyondTheLimitAreRejectedWithoutBeingFetched() {
            StringBuilder extra = new StringBuilder();
            for (int i = 0; i < 100; i++) {
                extra.append("  - url: https://acme.example.com/k1/extra-")
                        .append(i)
                        .append(".jpg\n    role: GALLERY\n    source: MANUFACTURER\n");
            }
            ListingValidator.Validated v = validate(doc().replace("compliance:\n", extra + "compliance:\n"));
            assertThat(v.passed()).isFalse();
            assertThat(v.issues())
                    .anyMatch(i -> i.code().equals("FIELD_TYPE")
                            && "images".equals(i.location().path()));
            assertThat(catalog.inspected).isEqualTo(ListingValidator.MAX_IMAGES);
        }

        @Test
        void uploadIdNotFoundAndNonHttpUrl() {
            String md =
                    doc().replace("  - url: https://acme.example.com/k1/white-front.jpg", "  - uploadId: up_8f2c41");
            assertThat(issue(validate(md), "IMAGE_FETCH_FAILED").location().path())
                    .isEqualTo("images[1].uploadId");
            String ftp = doc().replace("https://acme.example.com/k1/white-front.jpg", "ftp://acme.example.com/w.jpg");
            assertThat(issue(validate(ftp), "FIELD_TYPE").location().path()).isEqualTo("images[1].url");
        }

        @Test
        void sourceMissingAndMainRequired() {
            String md = doc().replace("    source: MANUFACTURER\n  - url", "  - url")
                    .replace("role: MAIN", "role: GALLERY");
            ListingValidator.Validated v = validate(md);
            assertThat(issue(v, "IMAGE_SOURCE_MISSING").location().path()).isEqualTo("images[0].source");
            assertThat(v.issues())
                    .anyMatch(i -> i.code().equals("FIELD_REQUIRED")
                            && "images".equals(i.location().path()));
        }

        @Test
        void variantSkusMustReferenceVariants() {
            Issue i = issue(
                    validate(doc().replace("variantSkus: [ACME-K1-WHT]", "variantSkus: [NOPE]")), "ENUM_NOT_ALLOWED");
            assertThat(i.location().path()).isEqualTo("images[1].variantSkus");
        }
    }

    // ------------------------------------------------------------------ 内容

    @Nested
    class Content {
        @Test
        void prohibitedWordsAndAllCaps() {
            ListingValidator.Validated v = validate(
                    doc().replace("- Full-size layout with dedicated media keys", "- The #1 best seller keyboard"));
            Issue i = issue(v, "CONTENT_PROHIBITED_WORD");
            assertThat(i.location().section()).isEqualTo("Key Features");
            assertThat(i.location().line()).isEqualTo(52);
            Issue caps = issue(
                    validate(doc().replace("Acme K1 Wireless Mechanical", "Acme K1 WIRELESS Mechanical")),
                    "CONTENT_PROHIBITED_WORD");
            assertThat(caps.severity()).isEqualTo(IssueSeverity.WARNING);
            assertThat(caps.location().section()).isEqualTo("Title");
            assertThat(caps.location().line()).isEqualTo(48);
        }

        @Test
        void everyOccurrenceIsReportedWithItsLine() {
            ListingValidator.Validated v = validate(doc().replace(
                            "- Full-size layout with dedicated media keys",
                            "- The best layout, guaranteed\n- 2 POWERFUL QUIET speeds")
                    .replace("for home and office.", "for home and office. Was $19.99, now $9."));
            List<Issue> prohibited = v.issues().stream()
                    .filter(i -> i.code().equals("CONTENT_PROHIBITED_WORD") && i.severity() == IssueSeverity.ERROR)
                    .toList();
            assertThat(prohibited)
                    .extracting(Issue::message)
                    .containsExactly("Contains \"best\".", "Contains \"guaranteed\".");
            assertThat(prohibited).extracting(i -> i.location().line()).containsExactly(52, 52);
            List<Issue> caps = v.issues().stream()
                    .filter(i -> i.code().equals("CONTENT_PROHIBITED_WORD") && i.severity() == IssueSeverity.WARNING)
                    .toList();
            assertThat(caps)
                    .extracting(Issue::message)
                    .containsExactly(
                            "Avoid all-caps words such as \"POWERFUL\".", "Avoid all-caps words such as \"QUIET\".");
            assertThat(caps).extracting(i -> i.location().line()).containsExactly(53, 53);
            assertThat(caps).extracting(i -> i.location().section()).containsOnly("Key Features");
            List<Issue> prices = v.issues().stream()
                    .filter(i -> i.code().equals("CONTENT_PRICE_OR_PROMO"))
                    .toList();
            assertThat(prices).extracting(Issue::message).containsExactly("Contains \"$19.99\".", "Contains \"$9\".");
            assertThat(prices).extracting(i -> i.location().section()).containsOnly("Description");
        }

        @Test
        void allCapsSuperlativeInTitle() {
            ListingValidator.Validated v = validate(doc().replace("Acme K1 Wireless", "BEST Acme K1 Wireless"));
            assertThat(v.issues())
                    .filteredOn(i -> i.code().equals("CONTENT_PROHIBITED_WORD"))
                    .extracting(Issue::severity)
                    .containsExactly(IssueSeverity.ERROR, IssueSeverity.WARNING);
            assertThat(v.passed()).isFalse();
            // 同样的文字重复出现在不同行时，各报各的行号
            ListingValidator.Validated twice =
                    validate(doc().replace("- Keyboard\n", "- Best keyboard\n- Best keyboard\n"));
            assertThat(twice.issues())
                    .filteredOn(i -> i.code().equals("CONTENT_PROHIBITED_WORD"))
                    .extracting(i -> i.location().line())
                    .doesNotHaveDuplicates()
                    .hasSize(2);
        }

        @Test
        void healthClaims() {
            ListingValidator.Validated v = validate(doc().replace(
                            "for home and office.", "for home and office. It helps prevent arthritis in your wrists."));
            assertThat(issue(v, "CONTENT_HEALTH_CLAIM").location().section()).isEqualTo("Description");
            assertThat(codes(validate(doc().replace("- Full-size layout", "- FDA approved full-size layout"))))
                    .contains("CONTENT_HEALTH_CLAIM");
            // “防滑”之类不算功效宣称
            assertThat(codes(validate(doc().replace(
                                    "for home and office.", "for home and office; rubber feet prevent slipping."))))
                    .doesNotContain("CONTENT_HEALTH_CLAIM");
        }

        @Test
        void priceAndPromotion() {
            ListingValidator.Validated v =
                    validate(doc().replace("Tactile Switches, Bluetooth", "Tactile Switches, Now $49.99"));
            assertThat(issue(v, "CONTENT_PRICE_OR_PROMO").location().section()).isEqualTo("Title");
            assertThat(codes(validate(doc().replace("- Keyboard", "- Keyboard with free shipping"))))
                    .contains("CONTENT_PRICE_OR_PROMO");
            assertThat(codes(validate(doc().replace(
                                    "deliveryModes: [PLATFORM]",
                                    "deliveryModes: [PLATFORM]\n  titleSuffix: 20% off today"))))
                    .contains("CONTENT_PRICE_OR_PROMO");
        }

        @Test
        void htmlAndLinks() {
            ListingValidator.Validated v =
                    validate(doc().replace("for home and office.", "for <b>home</b> and office."));
            Issue i = issue(v, "CONTENT_HTML");
            assertThat(i.location().section()).isEqualTo("Description");
            assertThat(i.location().line()).isEqualTo(56);
            assertThat(codes(validate(doc().replace("for home and office.", "for home. See https://acme.example.com"))))
                    .contains("CONTENT_HTML");
            // Sources 中的链接是允许的（黄金样例本身就有）
            assertThat(codes(validate(doc()))).doesNotContain("CONTENT_HTML");
        }

        @Test
        void titleLengthAndFeatureCount() {
            String longTitle = "Acme K1 " + "Keyboard ".repeat(20);
            ListingValidator.Validated v = validate(doc().replace(
                            "Acme K1 Wireless Mechanical Keyboard, Tactile Switches, Bluetooth and USB-C",
                            longTitle.trim()));
            assertThat(issue(v, "FIELD_TYPE").location().section()).isEqualTo("Title");
            ListingValidator.Validated few =
                    validate(doc().replace("- Rechargeable battery, charges over USB-C\n", ""));
            assertThat(issue(few, "FIELD_TYPE").location().section()).isEqualTo("Key Features");
        }

        @Test
        void emptySourcesAndDescription() {
            ListingValidator.Validated v = validate(doc().replaceAll("(?s)## Sources\n.*", "## Sources\n"));
            assertThat(issue(v, "FIELD_REQUIRED").location().section()).isEqualTo("Sources");
        }
    }

    // ------------------------------------------------------------------ 合规与配送限制、规格表

    @Nested
    class Compliance {
        @Test
        void categoryComplianceRequired() {
            ListingValidator.Validated v = validate(
                    doc().replace("  batteries: { type: LITHIUM_ION, contained: true, wattHours: 7.4 }\n", ""));
            assertThat(issue(v, "COMPLIANCE_REQUIRED").location().path()).isEqualTo("compliance.batteries");
            ListingValidator.Validated noBlock = validate(doc().replaceAll("(?s)compliance:\n.*?offer:", "offer:"));
            assertThat(issue(noBlock, "COMPLIANCE_REQUIRED").location().path()).isEqualTo("compliance.batteries");
        }

        @Test
        void childrenAndProp65Details() {
            String md = doc().replace("children: { isChildrenProduct: false }", "children: { isChildrenProduct: true }")
                    .replace("prop65: { required: false }", "prop65: { required: true, warningType: LEAD }");
            ListingValidator.Validated v = validate(md);
            assertThat(v.issues())
                    .filteredOn(i -> i.code().equals("COMPLIANCE_REQUIRED"))
                    .extracting(i -> i.location().path())
                    .contains(
                            "compliance.children.cpsiaCertNo",
                            "compliance.children.minAgeMonths",
                            "compliance.prop65.chemicals");
            assertThat(issue(v, "ENUM_NOT_ALLOWED").location().path()).isEqualTo("compliance.prop65.warningType");
        }

        @Test
        void standaloneLithiumNeedsHazmatAndHazmatBlocksApoFpo() {
            ListingValidator.Validated v = validate(doc().replace("contained: true", "packing: STANDALONE"));
            Issue i = issue(v, "SHIP_RESTRICTION_CONFLICT");
            assertThat(i.location().path()).isEqualTo("compliance.hazmat");
            String hazmat = doc().replace("hazmat: NONE", "hazmat: { hazmatClass: CLASS_9, unNumber: UN3481 }")
                    .replace(
                            "publish: false",
                            "shipRestriction: { noApoFpo: false, blockedStates: [CA, ZZ] }\npublish: false");
            ListingValidator.Validated h = validate(hazmat);
            assertThat(issue(h, "SHIP_RESTRICTION_CONFLICT").location().path()).isEqualTo("shipRestriction.noApoFpo");
            assertThat(issue(h, "ENUM_NOT_ALLOWED").location().path()).isEqualTo("shipRestriction.blockedStates");
            assertThat(validate(doc().replace("hazmat: NONE", "hazmat: { hazmatClass: CLASS_9, unNumber: UN3481 }"))
                            .issues())
                    .isEmpty();
        }

        @Test
        void specificationRowConflictingWithHeaderIsAWarning() {
            String md = doc().replace(
                            "| Cable | USB-C to USB-A, 5 ft |",
                            "| Cable | USB-C to USB-A, 5 ft |\n| switch_type | Linear |");
            ListingValidator.Validated v = validate(md);
            Issue i = issue(v, "SPECIFICATION_CONFLICT");
            assertThat(i.severity()).isEqualTo(IssueSeverity.WARNING);
            assertThat(i.location().section()).isEqualTo("Specifications");
            assertThat(i.location().line()).isEqualTo(65);
            assertThat(v.passed()).isTrue();
            assertThat(v.doc().attributes().get("switch_type").values()).containsExactly("Tactile");
        }

        @Test
        void specificationRowsCompareNumberAndUnit() {
            String header = doc().replace("  layout: Full-size", "  layout: Full-size\n  battery_life: 30");
            String agree = header.replace(
                    "| Cable | USB-C to USB-A, 5 ft |",
                    "| Cable | USB-C to USB-A, 5 ft |\n| Battery life | Up to 30 hours |");
            ListingValidator.Validated ok = validate(agree);
            assertThat(codes(ok)).doesNotContain("SPECIFICATION_CONFLICT");
            assertThat(ok.doc().specifications())
                    .extracting(ListingDocument.SpecRow::name)
                    .containsExactly("Battery");

            String differ = header.replace(
                    "| Cable | USB-C to USB-A, 5 ft |",
                    "| Cable | USB-C to USB-A, 5 ft |\n| Battery Life (hours) | 20 hrs |");
            Issue i = issue(validate(differ), "SPECIFICATION_CONFLICT");
            assertThat(i.message()).contains("attributes.battery_life").contains("30 hours");
            assertThat(i.expected()).isEqualTo("30 hours");

            String unit = header.replace(
                    "| Cable | USB-C to USB-A, 5 ft |",
                    "| Cable | USB-C to USB-A, 5 ft |\n| Battery life | 30 minutes |");
            assertThat(codes(validate(unit))).contains("SPECIFICATION_CONFLICT");

            // 头部没写：行按同一规则并入属性（数值去掉单位）
            ListingValidator.Validated merged = validate(doc().replace(
                            "| Cable | USB-C to USB-A, 5 ft |",
                            "| Cable | USB-C to USB-A, 5 ft |\n| Battery life | 40 hrs |"));
            assertThat(merged.doc().attributes().get("battery_life").number()).isEqualByComparingTo("40");
            // 多选按集合比较、单选忽略大小写
            String multi = doc().replace(
                            "| Cable | USB-C to USB-A, 5 ft |",
                            "| Cable | USB-C to USB-A, 5 ft |\n| Connectivity | usb-c and Bluetooth |\n| Switch type | tactile |");
            assertThat(codes(validate(multi))).doesNotContain("SPECIFICATION_CONFLICT");
        }

        @Test
        void malformedSpecificationTable() {
            ListingValidator.Validated v = validate(doc().replace("| Name | Value |", "| Key | Val | Extra |"));
            assertThat(issue(v, "FIELD_TYPE").location().section()).isEqualTo("Specifications");
        }

        @Test
        void warrantyAndReturnPolicy() {
            String md = doc().replace(
                            "deliveryModes: [PLATFORM]",
                            "deliveryModes: [PLATFORM]\n  warrantyTermsId: 32\n  returnPolicy: { returnable: true, returnDays: 500 }");
            ListingValidator.Validated v = validate(md);
            assertThat(issue(v, "ENUM_NOT_ALLOWED").location().path()).isEqualTo("offer.warrantyTermsId");
            assertThat(issue(v, "FIELD_TYPE").location().path()).isEqualTo("offer.returnPolicy.returnDays");
            String ok = doc().replace(
                            "deliveryModes: [PLATFORM]",
                            "deliveryModes: [PLATFORM]\n  warrantyTermsId: 31\n  returnPolicy: { returnable: true, returnDays: 30, buyerPaysReturnShipping: false }\nserviceOptions:\n  - { serviceOfferId: 88, mode: OPTIONAL }");
            assertThat(validate(ok).issues()).isEmpty();
        }

        @Test
        void serviceOptionsMustBeOwnServiceOffersOnPlatformDeliveredGoods() {
            java.util.function.Function<String, String> with =
                    options -> doc().replaceFirst("(?m)^publish:", options + "\npublish:");
            ListingValidator.Validated unknown =
                    validate(with.apply("serviceOptions:\n  - { serviceOfferId: 77, mode: OPTIONAL }"));
            assertThat(issue(unknown, "ENUM_NOT_ALLOWED").location().path())
                    .isEqualTo("serviceOptions[0].serviceOfferId");
            ListingValidator.Validated repeated = validate(
                    with.apply(
                            "serviceOptions:\n  - { serviceOfferId: 88, mode: OPTIONAL }\n  - { serviceOfferId: 88, mode: INCLUDED }"));
            assertThat(issue(repeated, "FIELD_TYPE").location().path()).isEqualTo("serviceOptions[1].serviceOfferId");
            String sellerDelivered = with.apply("serviceOptions:\n  - { serviceOfferId: 88, mode: OPTIONAL }")
                    .replace("deliveryModes: [PLATFORM]", "deliveryModes: [SELLER]\n  handlingDays: 2");
            assertThat(validate(sellerDelivered).issues().stream()
                            .filter(i -> "serviceOptions".equals(i.location().path()))
                            .map(i -> i.code()))
                    .contains("ENUM_NOT_ALLOWED");
            // 规范化文档保留“没写”与“空列表”的区别
            assertThat(validate(doc()).doc().serviceOptionsDeclared()).isFalse();
            ListingValidator.Validated empty = validate(with.apply("serviceOptions: []"));
            assertThat(empty.doc().serviceOptionsDeclared()).isTrue();
            assertThat(empty.doc().serviceOptions()).isEmpty();
        }
    }
}
