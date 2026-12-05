package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.api.CategoryAdminApi.B2bCategoryView;
import com.yuanyuan.b2b.api.ListingAdminApi;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingImportApi.ImportImage;
import com.yuanyuan.b2b.api.ListingImportApi.ImportOptions;
import com.yuanyuan.b2b.api.ListingImportApi.ImportTodo;
import com.yuanyuan.b2b.api.ProductTradeAdminApi;
import com.yuanyuan.b2b.api.ProductTradeAdminApi.ImportedTrade;
import com.yuanyuan.b2b.api.ProductTradeAdminApi.ProductTradeView;
import com.yuanyuan.b2b.api.ProductTradeAdminApi.SaveProductTradeCommand;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.b2b.api.SpecSheetImportApi;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetCategory;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetListing;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SheetProduct;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SpecSheetReport;
import com.yuanyuan.b2b.api.SpecSheetImportApi.SpecSheetRequest;
import com.yuanyuan.b2b.api.VariantItem;
import com.yuanyuan.product.api.CatalogAdminApi;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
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

/**
 * 规格表导入（b2b-#44）：一个系列 = 一个展示草稿 + 同一款下的多个变体产品 + 各自的内部底价；可选款式回填产品 id；底价不进展示内容；
 * 预演不写库；重跑不变；新增一行只补建那一个变体；后台改过的底价不覆盖；无条码按表名-行号导入并提示。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bSpecSheetImportIntegrationTest {

    static final long OP = 7701L;
    static final ImportOptions REAL = new ImportOptions(false, false);
    static final ImportOptions DRY = new ImportOptions(true, false);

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
    SpecSheetImportApi importer;

    @Autowired
    ListingAdminApi listings;

    @Autowired
    CategoryAdminApi categories;

    @Autowired
    ProductTradeAdminApi trades;

    @Autowired
    CatalogAdminApi catalog;

    @Test
    void dryRunWritesNothingThenRealRunCreatesSeriesWithVariantsAndFloorPrices() {
        Sheet s = new Sheet(2);
        SpecSheetReport dry = importer.importSheet(s.request(), DRY, OP);
        assertThat(dry.listings().created()).isEqualTo(1);
        assertThat(dry.productsCreated()).isEqualTo(2);
        assertThat(dry.category().created()).isEqualTo(1);
        assertThat(categories.list()).noneMatch(c -> c.slug().equals(s.catSlug));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM b2b_listing WHERE ref_no = ?")
                        .param(s.ref)
                        .query(Long.class)
                        .single())
                .isZero();

        SpecSheetReport first = importer.importSheet(s.request(), REAL, OP);
        assertThat(first.listings().created()).isEqualTo(1);
        assertThat(first.productsCreated()).isEqualTo(2);
        assertThat(first.trades().created()).isEqualTo(2);
        assertThat(first.category().created()).isEqualTo(1);

        B2bCategoryView cat = categories.list().stream()
                .filter(c -> c.slug().equals(s.catSlug))
                .findFirst()
                .orElseThrow();
        assertThat(cat.categoryIds()).hasSize(1);

        B2bListingView v = listing(s.ref);
        assertThat(v.categoryId()).isEqualTo(cat.id());
        assertThat(v.productIds()).hasSize(2);
        assertThat(v.content().variants()).extracting(VariantItem::productId).containsExactlyElementsOf(v.productIds());
        assertThat(v.content().variants().getFirst().name()).isEqualTo(new Bilingual("Rose 1", "玫瑰 1"));
        assertThat(v.content().variants().getFirst().code()).isEqualTo(s.gtins.getFirst());
        assertThat(v.content().variants().getFirst().imageKey()).isEqualTo(s.key("v1"));
        assertThat(v.content().ingredients().en()).startsWith("Petrolatum");
        assertThat(v.content().detailImages()).hasSize(2);
        assertThat(v.content().detailImages().getFirst().alt().en()).isEqualTo(s.title + " – detail 1");
        // 两个变体同一个款
        assertThat(v.productIds().stream()
                        .map(id -> catalog.getProduct(id).familyId())
                        .distinct())
                .containsExactly(v.familyId());

        List<ProductTradeView> t = trades.ofListing(v.id());
        assertThat(t)
                .extracting(ProductTradeView::floorPrice)
                .containsExactly(new BigDecimal("1.37"), new BigDecimal("2.07"));
        assertThat(t.getFirst().moqQty()).isEqualTo(5000);
        assertThat(t.getFirst().incoterm()).isEqualTo("EXW");
        assertThat(t.getFirst().raw()).containsEntry("inner_qty", "24");
        // 底价不进展示内容
        String contentJson = jdbc.sql("SELECT content FROM b2b_listing WHERE id = ?")
                .param(v.id())
                .query(String.class)
                .single();
        assertThat(contentJson).doesNotContain("1.37").doesNotContain("2.07").doesNotContain("EXW");

        int versionBefore = v.version();
        SpecSheetReport again = importer.importSheet(s.request(), REAL, OP);
        assertThat(again.listings().unchanged()).isEqualTo(1);
        assertThat(again.trades().unchanged()).isEqualTo(2);
        assertThat(again.productsCreated()).isZero();
        assertThat(again.category().unchanged()).isEqualTo(1);
        assertThat(listing(s.ref).version()).isEqualTo(versionBefore);
    }

    @Test
    void addedRowCreatesOnlyThatVariantAndManualFloorEditIsKept() {
        Sheet s = new Sheet(2);
        importer.importSheet(s.request(), REAL, OP);
        B2bListingView v = listing(s.ref);

        // 主管在后台改了第一个变体的底价
        ProductTradeView edited = trades.ofListing(v.id()).getFirst();
        trades.save(new SaveProductTradeCommand(
                edited.productId(), edited.version(), new BigDecimal("1.50"), "USD", "EXW", 5000, OP));

        Sheet more = s.withRows(3);
        SpecSheetReport r = importer.importSheet(more.request(), REAL, OP);
        assertThat(r.productsCreated()).isEqualTo(1);
        assertThat(r.listings().updated()).isEqualTo(1);
        assertThat(r.trades().created()).isEqualTo(1);
        assertThat(r.todos()).extracting(ImportTodo::code).contains("MANUAL_TRADE");

        B2bListingView after = listing(s.ref);
        assertThat(after.productIds()).hasSize(3).containsAll(v.productIds());
        assertThat(after.content().variants()).hasSize(3);
        assertThat(after.content().variants().get(2).productId())
                .isEqualTo(after.productIds().get(2));
        assertThat(trades.ofListing(v.id()).getFirst().floorPrice()).isEqualByComparingTo("1.50");

        // 勾选覆盖人工改动：底价回到表里的值
        SpecSheetReport overwrite = importer.importSheet(more.request(), new ImportOptions(false, true), OP);
        assertThat(overwrite.trades().updated()).isEqualTo(1);
        assertThat(trades.ofListing(v.id()).getFirst().floorPrice()).isEqualByComparingTo("1.37");
    }

    @Test
    void rowWithoutBarcodeIsImportedByRowKeyAndFlagged() {
        Sheet s = new Sheet(1).withoutGtin();
        SpecSheetReport r = importer.importSheet(s.request(), REAL, OP);
        assertThat(r.listings().created()).isEqualTo(1);
        assertThat(r.todos()).extracting(ImportTodo::code).contains("GTIN_MISSING");
        B2bListingView v = listing(s.ref);
        assertThat(v.content().variants().getFirst().code()).isEmpty();
        assertThat(catalog.getProduct(v.productIds().getFirst()).gtin()).isNull();
    }

    @Test
    void duplicateVariantNameRejectsTheSeries() {
        Sheet s = new Sheet(2).sameNames();
        SpecSheetReport r = importer.importSheet(s.request(), REAL, OP);
        assertThat(r.listings().created()).isZero();
        assertThat(r.todos()).extracting(ImportTodo::code).contains("VARIANT_NAME_INVALID");
    }

    // ---------------------------------------------------------------- 样例

    B2bListingView listing(String ref) {
        long id = jdbc.sql("SELECT id FROM b2b_listing WHERE ref_no = ?")
                .param(ref)
                .query(Long.class)
                .single();
        return listings.get(id);
    }

    /** 一个系列，rows 个变体；uid 保证类目、参考编号、条码在共享库里不重复。 */
    static final class Sheet {
        final String uid;
        final String ref;
        final String catSlug;
        final String title;
        final int rows;
        final List<String> gtins;
        boolean noGtin;
        boolean sameNames;

        Sheet(int rows) {
            this(UUID.randomUUID().toString().replace("-", "").substring(0, 8), rows, null);
        }

        private Sheet(String uid, int rows, List<String> gtins) {
            this.uid = uid;
            this.ref = "SS" + uid;
            this.catSlug = "cosmetics-" + uid;
            this.title = "Honey lip balm " + uid;
            this.rows = rows;
            this.gtins = new ArrayList<>(gtins == null ? List.of() : gtins);
            while (this.gtins.size() < rows) {
                this.gtins.add(ean13());
            }
        }

        Sheet withRows(int n) {
            Sheet s = new Sheet(uid, n, gtins);
            s.noGtin = noGtin;
            return s;
        }

        Sheet withoutGtin() {
            noGtin = true;
            return this;
        }

        Sheet sameNames() {
            sameNames = true;
            return this;
        }

        String key(String name) {
            return "product/b2b-import/" + uid + "-" + name + ".png";
        }

        ImportImage image(String name) {
            return new ImportImage(sha(key(name)), key(name));
        }

        SpecSheetRequest request() {
            List<SheetProduct> products = new ArrayList<>();
            for (int i = 1; i <= rows; i++) {
                String gtin = noGtin ? null : gtins.get(i - 1);
                String key = noGtin ? "Sheet-" + uid + "-" + i : gtin;
                int n = sameNames ? 1 : i;
                products.add(new SheetProduct(
                        key,
                        title + " – Rose " + n,
                        gtin,
                        new Bilingual("Rose " + n, "玫瑰 " + n),
                        new BigDecimal("0.02"),
                        new BigDecimal("3.5"),
                        "g",
                        image("v" + i),
                        new ImportedTrade(
                                null,
                                new BigDecimal(i == 1 ? "1.37" : i == 2 ? "2.07" : "2.50"),
                                "USD",
                                "EXW",
                                5000,
                                "Manuka Bee!R" + (11 + i),
                                Map.of("inner_qty", "24", "carton_qty", "192"))));
            }
            ListingContent base = new ListingContent(
                    new Bilingual(title, "蜂蜜润唇膏 " + uid),
                    new Bilingual("Moisturizing lip balm with honey.", "含蜂蜜的保湿润唇膏。"),
                    new Bilingual("A lip balm for everyday care.", "日常护理润唇膏。"),
                    null,
                    new BilingualList(List.of("Honey"), List.of("蜂蜜")),
                    null,
                    null,
                    List.of(new SpecRow(new Bilingual("Net weight", "净含量"), new Bilingual("3.5 g", "3.5 克"))),
                    null,
                    null,
                    new BilingualList(List.of("24 pcs / inner box"), List.of("24 支 / 中盒")),
                    new Bilingual("5,000 pcs", "5000 支"),
                    null,
                    null,
                    null,
                    5000);
            ListingContent content = new ListingContent(
                    base.title(),
                    base.shortText(),
                    base.description(),
                    base.badge(),
                    base.highlights(),
                    base.tags(),
                    base.useCases(),
                    base.specs(),
                    base.customization(),
                    base.customOptions(),
                    base.packaging(),
                    base.moq(),
                    base.sample(),
                    base.leadTime(),
                    base.documents(),
                    base.moqQty(),
                    new Bilingual("Petrolatum, Beeswax, Honey", "凡士林、蜂蜡、蜂蜜"),
                    List.of(),
                    List.of());
            SheetListing listing = new SheetListing(
                    ref,
                    "honey-lip-balm-" + uid,
                    1,
                    "Honey lip balm " + uid,
                    content,
                    List.of(image("main"), image("alt")),
                    List.of(image("d1"), image("d2")),
                    products);
            return new SpecSheetRequest(
                    new SheetCategory(
                            catSlug,
                            90,
                            new Bilingual("Cosmetics " + uid, "化妆品 " + uid),
                            new Bilingual("Lip and hand care for wholesale.", "批发用唇部与手部护理。"),
                            null,
                            null,
                            "Cosmetics " + uid),
                    List.of(listing));
        }
    }

    static String ean13() {
        StringBuilder b = new StringBuilder("69");
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < 10; i++) {
            b.append(r.nextInt(10));
        }
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            sum += (b.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return b.append((10 - sum % 10) % 10).toString();
    }

    static String sha(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
