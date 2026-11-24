package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.KbAdminApi;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingAdminApi.SaveListingCommand;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingImportApi;
import com.yuanyuan.b2b.api.ListingImportApi.ImportOptions;
import com.yuanyuan.b2b.api.ListingImportApi.ImportReport;
import com.yuanyuan.b2b.api.ListingImportApi.ImportRequest;
import com.yuanyuan.b2b.api.ListingImportApi.ImportTodo;
import com.yuanyuan.b2b.api.ListingStatus;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * B2B 步 1 T6：站点现有商品的初始导入（样例：3 个商品、2 个类目，站点 PRODUCT_CATALOG.json 的原样子集）。
 * 首次新建、重跑不变且不升版本不标待发布、改标题只更新一个且 slug 不变、预演不写库、en/zh 规格行数不等进待补、
 * 后台人工改过的默认不覆盖、发布不算人工改动、缺后台类目在「B2B 贸易」下建叶子、知识库拆分与违禁词、图片记录。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bImportIntegrationTest {

    static final long OP = 7601L;
    static final JsonMapper SNAKE = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ListingImportApi importer;

    @Autowired
    ListingAdminApi listings;

    @Autowired
    CategoryAdminApi categories;

    @Autowired
    KbAdminApi kb;

    @Autowired
    CatalogAdminApi catalog;

    @AfterAll
    void cleanKb() {
        // 知识库文章编码全局唯一（site-*、faq-*），别的测试类共用同一个库
        jdbc.sql("DELETE FROM b2b_kb_version WHERE article_id IN (SELECT id FROM b2b_kb_article"
                        + " WHERE code LIKE 'site-%' OR code LIKE 'faq-%')")
                .update();
        jdbc.sql("DELETE FROM b2b_kb_article WHERE code LIKE 'site-%' OR code LIKE 'faq-%'")
                .update();
        jdbc.sql("DELETE FROM b2b_import_item WHERE item_type = 'KB'").update();
    }

    // ---------------------------------------------------------------- 新建、重跑、更新

    @Test
    void firstRunCreatesDraftsRerunIsUnchangedAndTitleChangeUpdatesOneWithSameSlug() {
        Sample s = sample(false);
        ImportReport first = importer.importCatalog(s.request(), real(), OP);
        assertThat(first.created()).isEqualTo(3);
        assertThat(first.updated()).isZero();
        assertThat(first.unchanged()).isZero();
        assertThat(first.categories().created()).isEqualTo(2);
        assertThat(first.kb().created()).isZero();
        // 新建了后台类目：提示零售前补合规标记
        assertThat(first.todos()).extracting(ImportTodo::field).containsOnly("backendCategory");

        B2bListingView pins = listing(s.ref(1));
        assertThat(pins.status()).isEqualTo(ListingStatus.DRAFT);
        assertThat(pins.slug()).isEqualTo(s.slug(1));
        assertThat(pins.content().title()).isEqualTo(new Bilingual("Custom enamel pin set", "定制珐琅徽章套装"));
        assertThat(pins.content().specs()).hasSize(6);
        assertThat(pins.content().specs().getFirst())
                .isEqualTo(new SpecRow(
                        new Bilingual("Material", "材质"), new Bilingual("Iron / zinc alloy, hard enamel", "铁/锌合金，硬珐琅")));
        assertThat(pins.content().highlights().en()).hasSize(4);
        assertThat(pins.content().packaging().en()).isEmpty();
        assertThat(pins.media()).hasSize(4);
        assertThat(pins.media().getFirst().objectKey()).isEqualTo(s.key(1, 1));
        // 与站点页面一致：每张图的替代文本就是商品标题
        assertThat(pins.media().getFirst().alt()).isEqualTo(new Bilingual("Custom enamel pin set", "定制珐琅徽章套装"));
        assertThat(pins.productIds()).hasSize(1);

        long dirtyBefore = generation();
        int versionBefore = pins.version();
        ImportReport again = importer.importCatalog(s.request(), real(), OP);
        assertThat(again.created()).isZero();
        assertThat(again.updated()).isZero();
        assertThat(again.unchanged()).isEqualTo(3);
        assertThat(again.categories().unchanged()).isEqualTo(2);
        assertThat(again.todos()).isEmpty();
        // 没变就不升版本、不标待发布
        assertThat(listing(s.ref(1)).version()).isEqualTo(versionBefore);
        assertThat(generation()).isEqualTo(dirtyBefore);

        // 站点改了一个标题：只更新这个，slug 不变
        ObjectNode changed = s.tree().deepCopy();
        ((ObjectNode) changed.get("products").get(0)).put("title_en", "Custom enamel pin set v2");
        ImportReport third = importer.importCatalog(s.with(changed), real(), OP);
        assertThat(third.created()).isZero();
        assertThat(third.updated()).isEqualTo(1);
        assertThat(third.unchanged()).isEqualTo(2);
        B2bListingView updated = listing(s.ref(1));
        assertThat(updated.content().title().en()).isEqualTo("Custom enamel pin set v2");
        assertThat(updated.slug()).isEqualTo(s.slug(1));
        assertThat(updated.version()).isEqualTo(versionBefore + 1);
        assertThat(updated.id()).isEqualTo(pins.id());
    }

    @Test
    void dryRunWritesNothing() {
        Sample s = sample(true);
        cleanKb();
        long listingsBefore = count("b2b_listing");
        long categoriesBefore = count("b2b_category");
        long itemsBefore = count("b2b_import_item");
        long familiesBefore = count("product_family");
        long articlesBefore = count("b2b_kb_article");
        int treeBefore = nodes(catalog.getCategoryTree());
        long dirtyBefore = generation();

        ImportReport r = importer.importCatalog(s.request(), new ImportOptions(true, false), OP);
        assertThat(r.created()).isEqualTo(3);
        assertThat(r.categories().created()).isEqualTo(2);
        assertThat(r.kb().created()).isEqualTo(4 + 2);
        assertThat(r.todos()).extracting(ImportTodo::field).contains("backendCategory");

        assertThat(count("b2b_listing")).isEqualTo(listingsBefore);
        assertThat(count("b2b_category")).isEqualTo(categoriesBefore);
        assertThat(count("b2b_import_item")).isEqualTo(itemsBefore);
        assertThat(count("product_family")).isEqualTo(familiesBefore);
        assertThat(count("b2b_kb_article")).isEqualTo(articlesBefore);
        assertThat(nodes(catalog.getCategoryTree())).isEqualTo(treeBefore);
        assertThat(generation()).isEqualTo(dirtyBefore);
        assertThat(listingExists(s.ref(1))).isFalse();
    }

    @Test
    void dryRunAfterRealRunReportsTheSameAsTheRealRerun() {
        Sample s = sample(false);
        importer.importCatalog(s.request(), real(), OP);
        ImportReport dry = importer.importCatalog(s.request(), new ImportOptions(true, false), OP);
        assertThat(dry.unchanged()).isEqualTo(3);
        assertThat(dry.created()).isZero();
        assertThat(dry.categories().unchanged()).isEqualTo(2);
        assertThat(dry.todos()).isEmpty();
    }

    // ---------------------------------------------------------------- 校验与待补

    @Test
    void specRowCountMismatchGoesToTodosAndOthersAreImported() {
        Sample s = sample(false);
        ObjectNode bad = s.tree().deepCopy();
        ((ArrayNode) bad.get("products").get(1).get("specs_zh")).remove(0);
        ImportReport r = importer.importCatalog(s.with(bad), real(), OP);
        assertThat(r.created()).isEqualTo(2);
        assertThat(r.todos()).anySatisfy(t -> {
            assertThat(t.refNo()).isEqualTo(s.ref(2));
            assertThat(t.field()).isEqualTo("specs");
        });
        assertThat(r.todos()).anySatisfy(t -> {
            assertThat(t.code()).isEqualTo("SPECS_ROWS_MISMATCH");
            assertThat(t.args()).containsExactly("5", "4");
        });
        assertThat(listingExists(s.ref(2))).isFalse();
        assertThat(listingExists(s.ref(1))).isTrue();
        assertThat(listingExists(s.ref(3))).isTrue();

        // 站点修好后重跑：补上这一个
        ImportReport fixed = importer.importCatalog(s.request(), real(), OP);
        assertThat(fixed.created()).isEqualTo(1);
        assertThat(fixed.unchanged()).isEqualTo(2);
    }

    @Test
    void emptySpecValueInEitherLanguageIsATodo() {
        Sample s = sample(false);
        ObjectNode bad = s.tree().deepCopy();
        ((ArrayNode) bad.get("products").get(0).get("specs_zh").get(0)).set(1, bad.stringNode(" "));
        ImportReport r = importer.importCatalog(s.with(bad), real(), OP);
        assertThat(r.created()).isEqualTo(2);
        assertThat(r.todos()).anySatisfy(t -> {
            assertThat(t.refNo()).isEqualTo(s.ref(1));
            assertThat(t.field()).isEqualTo("specs");
        });
    }

    @Test
    void sameValidationAsNormalSave_refSlugAndImageLimitsAreTodosNotBatchFailures() {
        Sample s = sample(false);
        ObjectNode bad = s.tree().deepCopy();
        ObjectNode p1 = (ObjectNode) bad.get("products").get(0);
        p1.put("ref", "X".repeat(33));
        ObjectNode p2 = (ObjectNode) bad.get("products").get(1);
        p2.put("page", "product-" + "a".repeat(81) + ".html");
        ImportReport r = importer.importCatalog(s.with(bad), real(), OP);
        assertThat(r.created()).isEqualTo(1);
        assertThat(r.todos()).extracting(ImportTodo::field).contains("ref", "slug");
        // 没有半截写入：失败的商品没有留下款
        assertThat(count("b2b_listing")).isGreaterThanOrEqualTo(1);
        assertThat(listingExists(s.ref(3))).isTrue();
    }

    /** 站点旧跳转占用的链接名：页面打不开，不导入，其余照常；预演也看得到。 */
    @Test
    void slugTakenByALegacyRedirectIsATodo() {
        Sample s = sample(false);
        ObjectNode bad = s.tree().deepCopy();
        ((ObjectNode) bad.get("products").get(1)).put("page", "product-ceramic-mug.html");
        for (ImportOptions o : List.of(new ImportOptions(true, false), real())) {
            ImportReport r = importer.importCatalog(s.with(bad), o, OP);
            assertThat(r.created()).isEqualTo(2);
            assertThat(r.todos()).anySatisfy(t -> {
                assertThat(t.refNo()).isEqualTo(s.ref(2));
                assertThat(t.field()).isEqualTo("slug");
                assertThat(t.code()).isEqualTo("SLUG_RESERVED");
                assertThat(t.args()).containsExactly("ceramic-mug");
            });
        }
        assertThat(listingExists(s.ref(2))).isFalse();
    }

    /** 已有的展示类目没绑定叶子类目：不擅自绑定、也不在别处建产品，新商品进待补；绑定后重跑补上。 */
    @Test
    void newProductsOfAnUnboundCategoryAreTodos() {
        Sample s = sample(false);
        ObjectNode withoutProducts = s.tree().deepCopy();
        ((ArrayNode) withoutProducts.get("products")).removeAll();
        ((ArrayNode) withoutProducts.get("categories").get(0).get("items")).removeAll();
        importer.importCatalog(s.with(withoutProducts), real(), OP);
        long catId = b2bCategoryId(s.categorySlug(0));
        List<Long> bound = categories.get(catId).categoryIds();
        jdbc.sql("DELETE FROM b2b_category_rel WHERE b2b_category_id = ?")
                .param(catId)
                .update();
        long families = count("product_family");
        int expected = s.tree().get("categories").get(0).get("items").size();
        for (ImportOptions o : List.of(new ImportOptions(true, false), real())) {
            ImportReport r = importer.importCatalog(s.request(), o, OP);
            assertThat(r.todos().stream().filter(t -> t.code().equals("CATEGORY_NOT_BOUND")))
                    .hasSize(expected)
                    .allSatisfy(t -> assertThat(t.field()).isEqualTo("backendCategory"));
            assertThat(r.created()).isEqualTo(3 - expected);
        }
        assertThat(count("product_family")).isEqualTo(families + 3 - expected);
        jdbc.sql(
                        "INSERT INTO b2b_category_rel (b2b_category_id, category_id, created_at) VALUES (?, ?, UTC_TIMESTAMP(3))")
                .params(catId, bound.getFirst())
                .update();
        assertThat(importer.importCatalog(s.request(), real(), OP).created()).isEqualTo(expected);
    }

    /** 类目文字命中违禁词：新类目不建（其下商品跳过），已有的不覆盖、商品照常。 */
    @Test
    void blockedCategoryTextIsATodo() {
        Sample s = sample(false);
        ObjectNode bad = s.tree().deepCopy();
        ((ObjectNode) bad.get("categories").get(0)).put("intro_en", "From a trusted supplier");
        ImportReport dry = importer.importCatalog(s.with(bad), new ImportOptions(true, false), OP);
        ImportReport r = importer.importCatalog(s.with(bad), real(), OP);
        for (ImportReport x : List.of(dry, r)) {
            assertThat(x.todos()).anySatisfy(t -> {
                assertThat(t.refNo()).isEqualTo(s.categorySlug(0));
                assertThat(t.code()).isEqualTo("CATEGORY_BLOCKED");
                assertThat(t.args()).containsExactly("supplier");
            });
        }
        assertThat(r.categories().created()).isEqualTo(1);
        assertThat(dry.categories().created()).isEqualTo(1);
        importer.importCatalog(s.request(), real(), OP);
        ImportReport again = importer.importCatalog(s.with(bad), real(), OP);
        assertThat(again.categories().updated()).isZero();
        assertThat(again.todos()).extracting(ImportTodo::code).containsExactly("CATEGORY_BLOCKED");
        assertThat(again.unchanged()).isEqualTo(3);
    }

    @Test
    void imageKeysOutsidePublicPrefixAreRejected() {
        Sample s = sample(false);
        ObjectNode bad = s.tree().deepCopy();
        ((ObjectNode) bad.get("products").get(0).get("images").get(0)).put("key", "private/evidence/x.webp");
        ImportReport r = importer.importCatalog(s.with(bad), real(), OP);
        assertThat(r.created()).isEqualTo(2);
        assertThat(r.todos()).anySatisfy(t -> {
            assertThat(t.refNo()).isEqualTo(s.ref(1));
            assertThat(t.field()).isEqualTo("images");
        });
    }

    @Test
    void slugTakenByAnotherListingIsATodoWithoutLeavingAProduct() {
        Sample s = sample(false);
        importer.importCatalog(s.request(), real(), OP);
        long families = count("product_family");
        // 站点把另一个商品的页面改成了已被占用的 slug
        ObjectNode bad = s.tree().deepCopy();
        ObjectNode extra = ((ObjectNode) bad.get("products").get(2)).deepCopy();
        extra.put("ref", s.ref(3) + "N");
        extra.put("id", "dup-slug");
        ((ArrayNode) bad.get("categories").get(0).get("items")).add("dup-slug");
        ((ArrayNode) bad.get("products")).add(extra);
        ((ObjectNode) bad.get("products").get(3)).put("page", "product-" + s.slug(1) + ".html");
        ImportReport r = importer.importCatalog(s.with(bad), real(), OP);
        assertThat(r.created()).isZero();
        assertThat(r.unchanged()).isEqualTo(3);
        assertThat(r.todos()).anySatisfy(t -> {
            assertThat(t.refNo()).isEqualTo(s.ref(3) + "N");
            assertThat(t.field()).isEqualTo("slug");
        });
        assertThat(count("product_family")).isEqualTo(families);
        assertThat(listingExists(s.ref(3) + "N")).isFalse();
    }

    // ---------------------------------------------------------------- 人工改动

    @Test
    void manuallyChangedListingIsNotOverwrittenUnlessAsked() {
        Sample s = sample(false);
        importer.importCatalog(s.request(), real(), OP);
        B2bListingView v = listing(s.ref(1));
        ListingContent mine = new ListingContent(
                new Bilingual("Hand edited", "人工改的"),
                v.content().shortText(),
                v.content().description(),
                v.content().badge(),
                v.content().highlights(),
                v.content().tags(),
                v.content().useCases(),
                v.content().specs(),
                v.content().customization(),
                v.content().customOptions(),
                v.content().packaging(),
                v.content().moq(),
                v.content().sample(),
                v.content().leadTime(),
                v.content().documents(),
                v.content().moqQty());
        listings.save(new SaveListingCommand(
                v.id(),
                v.version(),
                v.familyId(),
                v.productIds(),
                v.refNo(),
                v.slug(),
                v.categoryId(),
                v.sort(),
                mine,
                v.media(),
                OP));

        // 站点也改了标题：人工改过的不动，进待补
        ObjectNode siteEdit = s.tree().deepCopy();
        ((ObjectNode) siteEdit.get("products").get(0)).put("title_en", "Site edit");
        ImportReport r = importer.importCatalog(s.with(siteEdit), real(), OP);
        assertThat(r.updated()).isZero();
        assertThat(r.unchanged()).isEqualTo(2);
        assertThat(r.todos()).singleElement().satisfies(t -> {
            assertThat(t.refNo()).isEqualTo(s.ref(1));
            assertThat(t.field()).isEqualTo("manual");
        });
        assertThat(listing(s.ref(1)).content().title().en()).isEqualTo("Hand edited");

        ImportReport forced = importer.importCatalog(s.with(siteEdit), new ImportOptions(false, true), OP);
        assertThat(forced.updated()).isEqualTo(1);
        assertThat(listing(s.ref(1)).content().title().en()).isEqualTo("Site edit");
    }

    @Test
    void publishingIsNotAManualChangeAndAPublishedListingCanBeUpdated() {
        Sample s = sample(false);
        importer.importCatalog(s.request(), real(), OP);
        B2bListingView v = listing(s.ref(3));
        listings.publish(v.id(), v.version(), OP);
        assertThat(listing(s.ref(3)).status()).isEqualTo(ListingStatus.PUBLISHED);

        ImportReport same = importer.importCatalog(s.request(), real(), OP);
        assertThat(same.unchanged()).isEqualTo(3);
        assertThat(same.todos()).isEmpty();

        ObjectNode edit = s.tree().deepCopy();
        ((ObjectNode) edit.get("products").get(2)).put("title_en", "Foaming cleanser v2");
        ImportReport r = importer.importCatalog(s.with(edit), real(), OP);
        assertThat(r.updated()).isEqualTo(1);
        B2bListingView after = listing(s.ref(3));
        assertThat(after.status()).isEqualTo(ListingStatus.PUBLISHED);
        assertThat(after.content().title().en()).isEqualTo("Foaming cleanser v2");
        assertThat(after.slug()).isEqualTo(s.slug(3));
    }

    @Test
    void listingAlreadyThereWithoutImportRecordAndSameContentIsAdopted() {
        Sample s = sample(false);
        importer.importCatalog(s.request(), real(), OP);
        jdbc.sql("DELETE FROM b2b_import_item WHERE item_type = 'LISTING' AND item_key = ?")
                .param(s.ref(2))
                .update();
        ImportReport r = importer.importCatalog(s.request(), real(), OP);
        assertThat(r.unchanged()).isEqualTo(3);
        assertThat(r.todos()).isEmpty();
    }

    // ---------------------------------------------------------------- 后台类目

    @Test
    void missingBackendCategoryIsCreatedUnderB2bTradeRootAndExistingLeafIsReused() {
        Sample s = sample(false);
        String reused = s.categoryLabel(0);
        long root = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, 0, "Existing root " + s.uid(), 1, null, null, null, List.of(), null, null));
        long existing = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, root, reused, 1, null, null, null, List.of(), null, null));
        ImportReport r = importer.importCatalog(s.request(), real(), OP);
        assertThat(r.created()).isEqualTo(3);
        // 只有第二个类目新建了后台叶子（第一个复用现有叶子）
        assertThat(r.todos()).singleElement().satisfies(t -> {
            assertThat(t.field()).isEqualTo("backendCategory");
            assertThat(t.refNo()).isEqualTo(s.categorySlug(1));
        });
        CategoryNode tradeRoot = catalog.getCategoryTree().stream()
                .filter(n -> n.name().equals("B2B 贸易") && n.parentId() == 0)
                .findFirst()
                .orElseThrow();
        assertThat(tradeRoot.children()).extracting(CategoryNode::name).contains(s.categoryLabel(1));
        assertThat(tradeRoot.children())
                .filteredOn(n -> n.name().equals(s.categoryLabel(1)))
                .singleElement()
                .satisfies(n -> {
                    assertThat(n.leaf()).isTrue();
                    assertThat(n.complianceFlags()).isEmpty();
                });
        assertThat(categories.get(b2bCategoryId(s.categorySlug(0))).categoryIds())
                .containsExactly(existing);
        // 重跑：不再重复建后台类目
        int nodes = nodes(catalog.getCategoryTree());
        importer.importCatalog(s.request(), real(), OP);
        assertThat(nodes(catalog.getCategoryTree())).isEqualTo(nodes);
    }

    @Test
    void categoryGetsFirstProductImageAsCoverAndCategorySlugIsTheSiteId() {
        Sample s = sample(false);
        importer.importCatalog(s.request(), real(), OP);
        var c = categories.get(b2bCategoryId(s.categorySlug(0)));
        assertThat(c.slug()).isEqualTo(s.categorySlug(0));
        assertThat(c.name().en()).isEqualTo(s.categoryLabel(0));
        assertThat(c.name().zh()).isNotBlank();
        assertThat(c.intro().en()).isNotBlank();
        assertThat(c.coverKey()).isEqualTo(s.key(1, 1));
        assertThat(c.coverAlt().complete()).isTrue();
        assertThat(c.enabled()).isTrue();
    }

    @Test
    void explicitCategoryCoverIsUsedAndRecorded() {
        Sample s = sample(false);
        ObjectNode withCover = s.tree().deepCopy();
        String key = "product/b2b-import/cover-" + s.uid() + ".webp";
        ObjectNode cat = (ObjectNode) withCover.get("categories").get(1);
        cat.putObject("cover").put("sha256", sha(key)).put("key", key);
        cat.put("cover_alt_en", "Beauty category").put("cover_alt_zh", "美妆品类");
        importer.importCatalog(s.with(withCover), real(), OP);
        var c = categories.get(b2bCategoryId(s.categorySlug(1)));
        assertThat(c.coverKey()).isEqualTo(key);
        assertThat(c.coverAlt()).isEqualTo(new Bilingual("Beauty category", "美妆品类"));
        assertThat(importer.knownImages(List.of(sha(key)))).containsEntry(sha(key), key);
        // 第一个类目没给封面：取它第一个商品的首图，替代文本用类目名
        var first = categories.get(b2bCategoryId(s.categorySlug(0)));
        assertThat(first.coverKey()).isEqualTo(s.key(1, 1));
        assertThat(first.coverAlt().en()).isEqualTo(s.categoryLabel(0));
        // 重跑不变
        assertThat(importer.importCatalog(s.with(withCover), real(), OP)
                        .categories()
                        .unchanged())
                .isEqualTo(2);
    }

    @Test
    void parallelImportsCreateOneRootAndOneLeafPerCategory() throws Exception {
        Sample s = sample(false);
        ImportRequest req = s.request();
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            List<java.util.concurrent.Future<ImportReport>> runs = new java.util.ArrayList<>();
            for (int i = 0; i < 2; i++) {
                runs.add(pool.submit(() -> {
                    go.await();
                    return importer.importCatalog(req, real(), OP);
                }));
            }
            go.countDown();
            for (var f : runs) {
                f.get(60, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        List<CategoryNode> tree = catalog.getCategoryTree();
        assertThat(tree.stream().filter(n -> n.parentId() == 0 && n.name().equals("B2B 贸易")))
                .hasSize(1);
        for (int i = 0; i < 2; i++) {
            String label = s.categoryLabel(i);
            assertThat(count(tree, label)).as(label).isEqualTo(1);
        }
        // 每个商品只有一条展示内容；再跑一次全部没变
        assertThat(jdbc.sql("SELECT COUNT(*) FROM b2b_listing WHERE ref_no LIKE ?")
                        .param("T6" + s.uid() + "-%")
                        .query(Long.class)
                        .single())
                .isEqualTo(3);
        ImportReport again = importer.importCatalog(req, real(), OP);
        assertThat(again.created()).isZero();
        assertThat(again.unchanged()).isEqualTo(3);
    }

    static long count(List<CategoryNode> tree, String name) {
        long n = 0;
        for (CategoryNode c : tree) {
            n += (c.name().equals(name) ? 1 : 0) + count(c.children() == null ? List.of() : c.children(), name);
        }
        return n;
    }

    // ---------------------------------------------------------------- 真实数据（环境变量给路径，不入库）

    /**
     * 用站点真实的 PRODUCT_CATALOG.json（B2B_IMPORT_REAL_SITE_DIR 指向导出目录；不设则跳过）在一次性数据库上预演、真跑、重跑：
     * 24 个商品、5 个类目、知识库 4 + 5 篇。B2B_IMPORT_REPORT_OUT 给了路径就把报告写进去。
     */
    @Test
    void realSiteCatalogDryRunImportAndRerun() throws Exception {
        String dir = System.getenv("B2B_IMPORT_REAL_SITE_DIR");
        org.junit.jupiter.api.Assumptions.assumeTrue(dir != null && !dir.isBlank(), "B2B_IMPORT_REAL_SITE_DIR 未设置");
        ObjectNode tree = (ObjectNode) SNAKE.readTree(java.nio.file.Files.readString(
                java.nio.file.Path.of(dir, "PRODUCT_CATALOG.json"), StandardCharsets.UTF_8));
        for (JsonNode p : tree.get("products")) {
            ObjectNode o = (ObjectNode) p;
            ArrayNode images = o.putArray("images");
            for (int i = 1; i <= 4; i++) {
                String key = "product/b2b-import/real/" + o.get("image").asString() + "-" + i + ".webp";
                images.addObject().put("sha256", sha(key)).put("key", key);
            }
        }
        ImportRequest req = SNAKE.treeToValue(tree, ImportRequest.class);
        cleanKb();
        long baseline = count("b2b_listing");
        StringBuilder out = new StringBuilder();
        ImportReport dry = importer.importCatalog(req, new ImportOptions(true, false), OP);
        report(out, "预演", dry);
        assertThat(dry.created()).isEqualTo(24);
        assertThat(dry.categories().created()).isEqualTo(5);
        assertThat(dry.kb().created()).isEqualTo(4 + 5);
        assertThat(count("b2b_listing")).isEqualTo(baseline);

        ImportReport real = importer.importCatalog(req, real(), OP);
        report(out, "真跑", real);
        assertThat(real.created()).isEqualTo(24);
        assertThat(real.categories().created()).isEqualTo(5);
        assertThat(real.kb().created()).isEqualTo(4 + 5);
        assertThat(count("b2b_listing")).isEqualTo(baseline + 24);

        ImportReport again = importer.importCatalog(req, real(), OP);
        report(out, "重跑", again);
        assertThat(again.created()).isZero();
        assertThat(again.updated()).isZero();
        assertThat(again.unchanged()).isEqualTo(24);
        assertThat(again.categories().unchanged()).isEqualTo(5);
        assertThat(again.kb().unchanged()).isEqualTo(9);

        // 导入后各商品现在能不能发布（只看判定，不发布）
        List<String> notReady = new java.util.ArrayList<>();
        for (var v : listings.search(
                        new ListingAdminApi.B2bListingQuery(null, null, "VS-"),
                        new com.yuanyuan.common.PageQuery(1, 100))
                .items()) {
            var check = listings.check(v.id());
            if (v.refNo().startsWith("VS-") && !check.ok()) {
                notReady.add(v.refNo() + " " + check.reasonKeys());
            }
        }
        out.append("导入后不能直接发布的商品：").append(notReady).append('\n');
        String path = System.getenv("B2B_IMPORT_REPORT_OUT");
        if (path != null && !path.isBlank()) {
            java.nio.file.Files.writeString(java.nio.file.Path.of(path), out.toString(), StandardCharsets.UTF_8);
        }
        assertThat(notReady).isEmpty();
    }

    private static void report(StringBuilder out, String title, ImportReport r) {
        out.append("== ").append(title).append(" ==\n");
        out.append("商品 新建 ")
                .append(r.created())
                .append(" 更新 ")
                .append(r.updated())
                .append(" 没变 ")
                .append(r.unchanged())
                .append('\n');
        out.append("类目 ").append(r.categories()).append('\n');
        out.append("知识库 ").append(r.kb()).append('\n');
        out.append("待补 ").append(r.todos().size()).append('\n');
        r.todos()
                .forEach(t -> out.append("  - [")
                        .append(t.field())
                        .append("] ")
                        .append(t.refNo())
                        .append("：")
                        .append(t.code())
                        .append(t.args())
                        .append('\n'));
    }

    // ---------------------------------------------------------------- 知识库

    @Test
    void tradeInfoBecomesKnowledgeBaseDraftsAndBlockedTermsGoToTodos() {
        Sample s = sample(true);
        // 清掉可能残留的（同类测试共用库）
        cleanKb();
        ImportReport first = importer.importCatalog(s.request(), real(), OP);
        assertThat(first.kb().created()).isEqualTo(4 + 2);

        Map<String, KbAdminApi.KbArticleView> byCode = new java.util.HashMap<>();
        kb.list(null).forEach(a -> byCode.put(a.code(), a));
        // 标题与排序同站点自带的快照生成脚本（make-fixture.mjs）
        assertThat(byCode.get("site-note").latest().title()).isEqualTo(new Bilingual("Product page note", "商品页说明"));
        assertThat(byCode.get("site-packaging").latest().title())
                .isEqualTo(new Bilingual("Packaging & shipping", "包装与运输"));
        assertThat(byCode.get("site-terms").latest().title()).isEqualTo(new Bilingual("Trade terms", "交易条款"));
        assertThat(byCode.get("site-flow").latest().title()).isEqualTo(new Bilingual("How ordering works", "下单流程"));
        assertThat(byCode.get("site-note").sort()).isEqualTo(1);
        assertThat(byCode.get("site-flow").sort()).isEqualTo(4);
        assertThat(byCode.get("faq-1").sort()).isEqualTo(1);
        assertThat(byCode.get("faq-2").sort()).isEqualTo(2);
        assertThat(byCode.get("site-note").category()).isEqualTo(KbCategory.COMPANY);
        assertThat(byCode.get("site-packaging").category()).isEqualTo(KbCategory.PACKAGING);
        assertThat(byCode.get("site-terms").category()).isEqualTo(KbCategory.TERMS);
        assertThat(byCode.get("site-flow").category()).isEqualTo(KbCategory.PROCESS);
        assertThat(byCode.get("faq-1").category()).isEqualTo(KbCategory.FAQ);
        assertThat(byCode.get("faq-2").category()).isEqualTo(KbCategory.FAQ);
        // 列表一行一条
        Bilingual flow = byCode.get("site-flow").latest().body();
        assertThat(flow.en().split("\n")).hasSize(6);
        assertThat(flow.zh().split("\n")).hasSize(6);
        // FAQ：标题 = 问，正文 = 答
        assertThat(byCode.get("faq-1").latest().title().en()).isEqualTo("Can I get samples first?");
        assertThat(byCode.get("faq-1").latest().title().zh()).isEqualTo("可以先拿样品吗？");
        assertThat(byCode.get("faq-1").latest().body().en()).startsWith("Yes. Sample cost");
        // 草稿，不自动发布
        assertThat(byCode.get("site-note").published()).isNull();
        assertThat(byCode.get("site-note").latest().status()).isEqualTo("DRAFT");

        ImportReport again = importer.importCatalog(s.request(), real(), OP);
        assertThat(again.kb().unchanged()).isEqualTo(6);
        assertThat(again.kb().created()).isZero();

        // 第二条 FAQ 的答案命中违禁词：进待补，其余照常
        ObjectNode blocked = s.tree().deepCopy();
        ((ArrayNode) blocked.get("trade_info").get("faq_en").get(1)).set(1, blocked.stringNode("Buy it on taobao."));
        ImportReport r = importer.importCatalog(s.with(blocked), real(), OP);
        assertThat(r.kb().updated()).isZero();
        assertThat(r.todos()).anySatisfy(t -> {
            assertThat(t.refNo()).isEqualTo("faq-2");
            assertThat(t.field()).isEqualTo("kb");
        });
    }

    @Test
    void knowledgeBaseManualChangeIsNotOverwritten() {
        Sample s = sample(true);
        cleanKb();
        importer.importCatalog(s.request(), real(), OP);
        KbAdminApi.KbArticleView note = kb.list(KbCategory.COMPANY).stream()
                .filter(a -> a.code().equals("site-note"))
                .findFirst()
                .orElseThrow();
        kb.saveDraft(new KbAdminApi.SaveKbDraftCommand(
                note.id(),
                "site-note",
                KbCategory.COMPANY,
                note.sort(),
                new Bilingual("Mine", "我的"),
                note.latest().body(),
                OP));
        ObjectNode siteEdit = s.tree().deepCopy();
        ((ObjectNode) siteEdit.get("trade_info")).put("note_en", "Site edit note");
        ImportReport r = importer.importCatalog(s.with(siteEdit), real(), OP);
        assertThat(r.kb().updated()).isZero();
        assertThat(r.todos()).anySatisfy(t -> {
            assertThat(t.refNo()).isEqualTo("site-note");
            assertThat(t.field()).isEqualTo("manual");
        });
    }

    // ---------------------------------------------------------------- 图片与来源字段

    @Test
    void importedImagesAreRecordedSoRerunsCanSkipUploads() {
        Sample s = sample(false);
        String known = sha(s.key(1, 1));
        assertThat(importer.knownImages(List.of(known))).isEmpty();
        importer.importCatalog(s.request(), real(), OP);
        assertThat(importer.knownImages(List.of(known, sha("nope")))).containsExactly(Map.entry(known, s.key(1, 1)));
    }

    @Test
    void sourceFieldsInTheInputAreIgnored() {
        Sample s = sample(false);
        ObjectNode withSource = s.tree().deepCopy();
        for (JsonNode p : withSource.get("products")) {
            ((ObjectNode) p).put("price", "9.99");
            ((ObjectNode) p).put("source_url", "https://detail.1688.com/offer/1.html");
            ((ObjectNode) p).put("supplier", "Acme Supplier Co.");
            ((ObjectNode) p).put("stock", 5);
        }
        ImportReport r = importer.importCatalog(s.with(withSource), real(), OP);
        assertThat(r.created()).isEqualTo(3);
        String stored = jdbc.sql("SELECT content FROM b2b_listing WHERE ref_no = ?")
                .param(s.ref(1))
                .query(String.class)
                .single();
        assertThat(stored).doesNotContain("1688", "Acme", "9.99");
        // 导入后与干净输入同一份内容：重跑不变
        assertThat(importer.importCatalog(s.request(), real(), OP).unchanged()).isEqualTo(3);
    }

    // ---------------------------------------------------------------- 辅助

    static ImportOptions real() {
        return new ImportOptions(false, false);
    }

    B2bListingView listing(String ref) {
        long id = jdbc.sql("SELECT id FROM b2b_listing WHERE ref_no = ?")
                .param(ref)
                .query(Long.class)
                .single();
        return listings.get(id);
    }

    boolean listingExists(String ref) {
        return jdbc.sql("SELECT COUNT(*) FROM b2b_listing WHERE ref_no = ?")
                        .param(ref)
                        .query(Long.class)
                        .single()
                > 0;
    }

    long b2bCategoryId(String slug) {
        return jdbc.sql("SELECT id FROM b2b_category WHERE slug = ?")
                .param(slug)
                .query(Long.class)
                .single();
    }

    long count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    long generation() {
        return jdbc.sql("SELECT generation FROM b2b_publish_request WHERE id = 1")
                .query(Long.class)
                .single();
    }

    static int nodes(List<CategoryNode> tree) {
        int n = 0;
        for (CategoryNode c : tree) {
            n += 1 + nodes(c.children() == null ? List.of() : c.children());
        }
        return n;
    }

    static String sha(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    Sample sample(boolean withTradeInfo) {
        try (InputStream in = getClass().getResourceAsStream("/b2b/site-catalog-sample.json")) {
            ObjectNode tree = (ObjectNode) SNAKE.readTree(in);
            String uid = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            int n = 0;
            for (JsonNode p : tree.get("products")) {
                ObjectNode o = (ObjectNode) p;
                n++;
                o.put("ref", "T6" + uid + "-" + n);
                o.put("page", "product-" + o.get("id").asString() + "-" + uid + ".html");
                ArrayNode images = o.putArray("images");
                for (int i = 1; i <= 4; i++) {
                    String key = "product/b2b-import/" + uid + "-" + n + "-" + i + ".webp";
                    images.addObject().put("sha256", sha(key)).put("key", key);
                }
            }
            for (JsonNode c : tree.get("categories")) {
                ObjectNode o = (ObjectNode) c;
                o.put("id", o.get("id").asString() + "-" + uid);
                o.put("label_en", o.get("label_en").asString() + " " + uid);
            }
            if (!withTradeInfo) {
                tree.remove("trade_info");
            }
            return new Sample(uid, tree);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    record Sample(String uid, ObjectNode tree) {
        ImportRequest request() {
            return SNAKE.treeToValue(tree, ImportRequest.class);
        }

        ImportRequest with(ObjectNode other) {
            return SNAKE.treeToValue(other, ImportRequest.class);
        }

        String ref(int n) {
            return "T6" + uid + "-" + n;
        }

        String slug(int n) {
            return tree.get("products")
                    .get(n - 1)
                    .get("page")
                    .asString()
                    .replace("product-", "")
                    .replace(".html", "");
        }

        String key(int product, int image) {
            return "product/b2b-import/" + uid + "-" + product + "-" + image + ".webp";
        }

        String categorySlug(int i) {
            return tree.get("categories").get(i).get("id").asString();
        }

        String categoryLabel(int i) {
            return tree.get("categories").get(i).get("label_en").asString();
        }
    }
}
