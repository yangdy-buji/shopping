package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.search.api.FloorType;
import com.yuanyuan.search.api.HomeApi;
import com.yuanyuan.search.api.MerchandisingAdminApi;
import com.yuanyuan.search.api.SearchApi;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.api.SearchApi.SearchQuery;
import com.yuanyuan.search.api.SearchApi.SearchResultView;
import com.yuanyuan.search.api.SearchIndexAdminApi;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.application.IndexRebuildService;
import com.yuanyuan.search.application.SearchCatalogSource;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 切片 4 搜索与 CMS 端到端（MySQL + Redis + OpenSearch 容器，商品数据源用内存替身，真实链路见 SearchChainIntegrationTest）：
 * 事件 → 按产品重建文档 → 关键词 / 类目 / 属性 / 排序查询 → 按款折叠与代表变体 → 无货换代表、下架移除 → 全量重建切别名；
 * 首页楼层配置（管理后台 HTTP）→ 买家首页接口；公开接口的缓存头与不下发 Cookie。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class SearchCmsIntegrationTest {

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

        @Bean
        static DynamicPropertyRegistrar opensearch() {
            return OpenSearchTestContainer.registrar();
        }

        @Bean
        FakeCatalog fakeCatalog() {
            return new FakeCatalog();
        }

        @Bean
        @Primary
        SearchCatalogSource testCatalogSource(FakeCatalog f) {
            return f;
        }

        @Bean
        @Primary
        PriceQueryApi testPriceQueryApi(FakeCatalog f) {
            return f.prices;
        }

        @Bean
        @Primary
        StockQueryApi testStockQueryApi(FakeCatalog f) {
            return f.stocks;
        }
    }

    /** 可变的商品 / 价格 / 库存替身（只测搜索语义，数据完全受控；真实实现串联见 SearchChainIntegrationTest）。 */
    static class FakeCatalog implements SearchCatalogSource {
        final Map<Long, ProductForIndex> products = new ConcurrentSkipListMap<>();
        final Map<Long, PriceQueryApi.ProductPriceSummaryView> summaries = new ConcurrentHashMap<>();
        final Map<Long, Boolean> stock = new ConcurrentHashMap<>();
        final List<FrontendCategory> categories = new ArrayList<>();

        final PriceQueryApi prices = new PriceQueryApi() {
            @Override
            public List<EffectivePriceView> getEffectivePrices(EffectivePriceQuery query) {
                return List.of();
            }

            @Override
            public Map<Long, ProductPriceSummaryView> getProductPriceSummaries(List<Long> productIds) {
                Map<Long, ProductPriceSummaryView> out = new java.util.HashMap<>();
                productIds.forEach(id -> Optional.ofNullable(summaries.get(id)).ifPresent(s -> out.put(id, s)));
                return out;
            }

            @Override
            public Map<Long, Boolean> hasEffectivePrice(List<Long> offerIds, Instant at) {
                return Map.of();
            }
        };

        final StockQueryApi stocks = offerIds -> offerIds.stream()
                .filter(stock::containsKey)
                .map(id -> new StockQueryApi.OfferStockView(
                        id, 0, BigDecimal.TEN, BigDecimal.ZERO, stock.get(id), List.of()))
                .toList();

        @Override
        public List<ProductForIndex> getProductsForIndex(Collection<Long> productIds) {
            return productIds.stream().map(products::get).filter(p -> p != null).toList();
        }

        @Override
        public CursorPage<Long> listIndexableProductIds(String cursor, int limit) {
            long after = cursor == null ? 0 : Long.parseLong(cursor);
            List<Long> ids = products.keySet().stream()
                    .filter(id -> id > after)
                    .limit(limit)
                    .toList();
            return new CursorPage<>(ids, ids.size() < limit ? null : String.valueOf(ids.getLast()));
        }

        @Override
        public List<FrontendCategory> frontendCategories() {
            return List.copyOf(categories);
        }

        /** 一个 offer（id = productId × 10）的产品。 */
        void put(
                long productId,
                long familyId,
                String title,
                long backendCategory,
                String color,
                long colorValueId,
                String price,
                boolean inStock,
                String status) {
            long offerId = productId * 10;
            products.put(
                    productId,
                    new ProductForIndex(
                            productId,
                            familyId,
                            status,
                            "GOODS",
                            title,
                            title.toLowerCase().replace(' ', '-'),
                            "0000" + productId,
                            "MDL-" + productId,
                            7L,
                            "Acme",
                            List.of(1L, backendCategory),
                            List.of(new AttrValue(501L, "Color", colorValueId, color, null)),
                            List.of("Dishwasher safe"),
                            "https://img.example.test/" + productId + ".jpg",
                            List.of(new OfferForIndex(
                                    offerId,
                                    1L,
                                    false,
                                    true,
                                    false,
                                    FulfillmentType.PHYSICAL,
                                    List.of(DeliveryBy.PLATFORM),
                                    false,
                                    Instant.parse("2026-11-01T00:00:00Z").plusSeconds(productId)))));
            summaries.put(
                    productId,
                    new PriceQueryApi.ProductPriceSummaryView(
                            productId, Money.usd(price), Money.usd(price), Money.usd("99.00"), offerId, 1));
            stock.put(offerId, inStock);
        }
    }

    @Autowired
    FakeCatalog catalog;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Autowired
    SearchApi search;

    @Autowired
    IndexRebuildService rebuild;

    @Autowired
    SearchIndexAdminApi indexAdmin;

    @Autowired
    MerchandisingAdminApi merchandising;

    @LocalServerPort
    int port;

    @LocalManagementPort
    int managementPort;

    final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void categories() {
        synchronized (catalog.categories) {
            if (catalog.categories.isEmpty()) {
                catalog.categories.add(new SearchCatalogSource.FrontendCategory(
                        100, null, "Kitchen", "kitchen", null, 1, List.of(1L)));
                catalog.categories.add(new SearchCatalogSource.FrontendCategory(
                        101, 100L, "Drinkware", "drinkware", null, 1, List.of(11L)));
                catalog.categories.add(new SearchCatalogSource.FrontendCategory(
                        102, 100L, "Cookware", "cookware", null, 2, List.of(12L)));
            }
        }
    }

    void publish(DomainEvent e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
    }

    void productChanged(long productId, long familyId) {
        publish(new ProductChanged(
                DomainEvent.newEventId(),
                String.valueOf(productId),
                Instant.now(),
                productId,
                familyId,
                ProductChangeType.EDITED,
                1,
                null,
                null));
    }

    SearchResultView query(String keyword, Long category, Map<Long, List<Long>> attrs, SortType sort) {
        return search.search(
                new SearchQuery(keyword, category, null, null, null, attrs, false, null, null, sort, 1, 24));
    }

    static List<Long> ids(SearchResultView r) {
        return r.items().stream().map(ItemCardView::productId).toList();
    }

    @Test
    void eventsKeepTheIndexInSyncAndFamiliesCollapseToARepresentativeVariant() {
        // 款 9001：红色（$12，便宜）与蓝色（$15）两个规格；款 9002：另一个杯子 $30
        catalog.put(90011, 9001, "Steel Travel Tumbler Red", 11, "Red", 1, "12.00", true, "ACTIVE");
        catalog.put(90012, 9001, "Steel Travel Tumbler Blue", 11, "Blue", 2, "15.00", true, "ACTIVE");
        catalog.put(90021, 9002, "Ceramic Travel Tumbler", 11, "White", 3, "30.00", true, "ACTIVE");
        productChanged(90011, 9001);
        publish(new OfferChanged(
                DomainEvent.newEventId(),
                "900120",
                Instant.now(),
                900120,
                90012L,
                1,
                OfferChangeType.ON_SHELF,
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                java.util.Set.of(),
                1,
                null));
        publish(new PriceChanged(
                DomainEvent.newEventId(),
                "900210",
                Instant.now(),
                900210,
                90021,
                1,
                "LIST",
                null,
                Money.usd("30.00"),
                1,
                Instant.now(),
                null));

        await().atMost(Duration.ofSeconds(20))
                .until(() -> query("tumbler", null, null, SortType.PRICE_ASC).total() == 2);
        SearchResultView r = query("tumbler", null, null, SortType.PRICE_ASC);
        assertThat(ids(r)).containsExactly(90011L, 90021L);
        ItemCardView card = r.items().getFirst();
        assertThat(card.variantCount()).isEqualTo(2);
        assertThat(card.familyId()).isEqualTo(9001);
        assertThat(card.minPrice()).isEqualTo(Money.usd("12.00"));
        assertThat(card.minStrikePrice()).isEqualTo(Money.usd("99.00"));
        assertThat(ids(query("tumbler", null, null, SortType.PRICE_DESC))).containsExactly(90021L, 90011L);
        // 同义词（tumbler, travel mug）与词干
        assertThat(query("travel mug", null, null, null).total()).isEqualTo(2);
        // 型号精确命中
        assertThat(ids(query("MDL-90021", null, null, null))).containsExactly(90021L);
        // 未输完的词按前缀召回（买家验收：cer → Ceramic）
        assertThat(ids(query("cer", null, null, null))).containsExactly(90021L);
        assertThat(ids(query("ceramic tum", null, null, null))).containsExactly(90021L);

        // 类目：前台父类目包含子类目映射的后台类目；类目分面按子类目计数
        assertThat(query(null, 101L, null, null).total()).isEqualTo(2);
        SearchResultView kitchen = query(null, 100L, null, null);
        assertThat(kitchen.total()).isGreaterThanOrEqualTo(2);
        assertThat(kitchen.facets())
                .anyMatch(f -> f.key().equals("category")
                        && f.buckets().stream().anyMatch(b -> b.label().equals("Drinkware")));
        assertThat(query("tumbler", 102L, null, null).total()).isZero();

        // 属性筛选先作用在产品上再折叠：选“蓝色”时代表变体就是蓝色那个
        SearchResultView blue = query("tumbler", null, Map.of(501L, List.of(2L)), null);
        assertThat(ids(blue)).containsExactly(90012L);
        assertThat(r.facets())
                .anyMatch(f -> f.key().equals("attr:501") && f.name().equals("Color"));
        assertThat(r.facets())
                .anyMatch(f -> f.key().equals("brand")
                        && f.buckets().getFirst().label().equals("Acme")
                        // 分面按款计数（3 个产品文档、2 款），与结果数同口径
                        && f.buckets().getFirst().count() == 2);

        // 红色无货 → 代表变体换成有货的蓝色
        catalog.stock.put(900110L, false);
        publish(new StockChanged(DomainEvent.newEventId(), "900110", Instant.now(), 900110, 90011, 1, false, null));
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        ids(query("tumbler", null, null, SortType.PRICE_ASC)).contains(90012L));
        assertThat(query("tumbler", null, null, SortType.PRICE_ASC)
                        .items()
                        .getFirst()
                        .inStock())
                .isTrue();

        // 蓝色下架 → 文档删除，款里只剩无货的红色
        catalog.products.computeIfPresent(
                90012L,
                (k, p) -> new SearchCatalogSource.ProductForIndex(
                        p.productId(),
                        p.familyId(),
                        p.status(),
                        p.productType(),
                        p.title(),
                        p.slug(),
                        p.gtin(),
                        p.modelNumber(),
                        p.brandId(),
                        p.brandName(),
                        p.categoryPath(),
                        p.searchableAttrs(),
                        p.bulletPoints(),
                        p.mainImage(),
                        List.of()));
        publish(new OfferChanged(
                DomainEvent.newEventId(),
                "900120",
                Instant.now(),
                900120,
                90012L,
                1,
                OfferChangeType.OFF_SHELF,
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                java.util.Set.of(),
                2,
                null));
        await().atMost(Duration.ofSeconds(20))
                .until(() ->
                        ids(query("tumbler", null, null, SortType.PRICE_ASC)).contains(90011L));
        ItemCardView red = query("tumbler", null, null, SortType.PRICE_ASC).items().stream()
                .filter(i -> i.familyId() == 9001)
                .findFirst()
                .orElseThrow();
        assertThat(red.variantCount()).isEqualTo(1);
        assertThat(red.inStock()).isFalse();
        assertThat(query("tumbler", null, null, null).total()).isEqualTo(2);
        // 仅看有货
        assertThat(search.search(
                                new SearchQuery("tumbler", null, null, null, null, null, true, null, null, null, 1, 24))
                        .total())
                .isEqualTo(1);

        // 产品封禁 → 删除
        catalog.put(90021, 9002, "Ceramic Travel Tumbler", 11, "White", 3, "30.00", true, "BLOCKED");
        productChanged(90021, 9002);
        await().atMost(Duration.ofSeconds(20))
                .until(() -> query("ceramic", null, null, null).total() == 0);
    }

    @Test
    void zeroResultsRetryWithFewerTermsAndSuggestSpelling() {
        catalog.put(91011, 9101, "Cast Iron Skillet", 12, "Black", 4, "40.00", true, "ACTIVE");
        productChanged(91011, 9101);
        await().atMost(Duration.ofSeconds(20))
                .until(() -> query("skillet", null, null, null).total() == 1);

        SearchResultView relaxed = query("skillet unicorn", null, null, null);
        assertThat(relaxed.relaxedQuery()).isTrue();
        assertThat(ids(relaxed)).containsExactly(91011L);

        SearchResultView typo = query("skilet", null, null, null);
        assertThat(typo.total()).isZero();
        assertThat(typo.didYouMean()).isEqualTo("skillet");

        assertThatThrownBy(() -> search.search(
                        new SearchQuery("x", null, null, null, null, null, false, null, null, null, 30, 48)))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("refine");
    }

    @Test
    void fullRebuildSwitchesTheAliasAndPicksUpProductsWithoutEvents() {
        String before = indexAdmin.status().aliasIndex();
        // 没发事件的产品只有全量重建能进索引
        catalog.put(92011, 9201, "Bamboo Cutting Board", 12, "Natural", 5, "22.00", true, "ACTIVE");
        Optional<String> rebuilt = rebuild.rebuildIfIdle();
        assertThat(rebuilt).isPresent();
        SearchIndexAdminApi.IndexStatusView status = indexAdmin.status();
        assertThat(status.aliasIndex()).isEqualTo(rebuilt.get()).isNotEqualTo(before);
        assertThat(status.indices()).containsExactly(rebuilt.get());
        assertThat(status.lastRebuildResult()).startsWith("SUCCESS");
        await().atMost(Duration.ofSeconds(10))
                .until(() -> query("bamboo", null, null, null).total() == 1);

        // 单个产品重建（管理后台入口）
        catalog.put(92012, 9202, "Bamboo Spoon Set", 12, "Natural", 5, "9.00", true, "ACTIVE");
        indexAdmin.reindexProduct(92012);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> query("bamboo", null, null, null).total() == 2);
    }

    /** 落一条满减活动（只测搜索按活动筛选，活动 CRUD 见 PromotionIntegrationTest）。 */
    void insertPromotion(long id, String scopeJson, String status, Instant startAt, Instant endAt) {
        jdbc.update(
                "INSERT INTO promotion (id, seller_id, type, name, scope, rules, include_sale_price, start_at, end_at,"
                        + " currency, bearer, status, created_by, created_at, updated_at)"
                        + " VALUES (?, 1, 'ORDER_THRESHOLD', 'Internal walnut push', ?, ?, 1, ?, ?, 'USD', 'SELLER', ?, 1,"
                        + " NOW(3), NOW(3))",
                id,
                scopeJson,
                "{\"tiers\":[{\"threshold\":{\"amount\":150,\"currency\":\"USD\"},"
                        + "\"discount\":{\"amount\":10,\"currency\":\"USD\"}}]}",
                java.sql.Timestamp.from(startAt),
                endAt == null ? null : java.sql.Timestamp.from(endAt),
                status);
    }

    /** 活动商品（“Shop qualifying items”，变更 iteration-5 #760）：真实 OpenSearch 上按活动范围筛选，活动结束即空结果。 */
    @Test
    void promotionFilterReturnsOnlyQualifyingItems() throws Exception {
        catalog.put(95011, 9501, "Walnut Serving Board", 12, "Brown", 6, "35.00", true, "ACTIVE");
        catalog.put(95012, 9502, "Walnut Salad Bowl", 12, "Brown", 6, "45.00", true, "ACTIVE");
        catalog.put(95013, 9503, "Walnut Coaster Set", 12, "Brown", 6, "15.00", true, "ACTIVE");
        productChanged(95011, 9501);
        productChanged(95012, 9502);
        productChanged(95013, 9503);
        await().atMost(Duration.ofSeconds(20))
                .until(() -> query("walnut", null, null, null).total() == 3);
        Instant now = Instant.now();
        // 圈 95011、95012，排除 95012（排除优先）；95013 不在范围
        String scope = "{\"productIds\":[95011,95012],\"excludeProductIds\":[95012],"
                + "\"includeServices\":false,\"subscriptionFirstPeriodOnly\":true}";
        insertPromotion(9_500_001L, scope, "ACTIVE", now.minusSeconds(3600), now.plusSeconds(86_400));
        insertPromotion(9_500_002L, scope, "ACTIVE", now.minusSeconds(7200), now.minusSeconds(60));
        insertPromotion(9_500_003L, scope, "SCHEDULED", now.plusSeconds(3600), null);

        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> active = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/catalog/search?promotion=9500001"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(active.statusCode()).as(active.body()).isEqualTo(200);
        JsonNode body = json.readTree(active.body());
        assertThat(body.get("total").asLong()).isEqualTo(1);
        assertThat(body.get("items").get(0).get("productId").asString()).isEqualTo("95011");
        // 标题用活动标签文案，不暴露运营填写的活动名
        assertThat(body.get("promotion").get("id").asString()).isEqualTo("9500001");
        assertThat(body.get("promotion").get("label").asString()).isEqualTo("Save $10 on $150+");

        // 与关键词同时用：两者取交集
        HttpResponse<String> keyword = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/catalog/search?q=bowl&promotion=9500001"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(json.readTree(keyword.body()).get("total").asLong()).isZero();

        for (String id : List.of("9500002", "9500003", "123456789")) {
            HttpResponse<String> gone = http.send(
                    HttpRequest.newBuilder(uri("/api/buyer/v1/catalog/search?promotion=" + id))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(gone.statusCode()).isEqualTo(200);
            JsonNode g = json.readTree(gone.body());
            assertThat(g.get("total").asLong()).as(id).isZero();
            assertThat(g.path("promotion").isMissingNode()
                            || g.path("promotion").isNull())
                    .as(id)
                    .isTrue();
        }
    }

    @Test
    void publicCatalogEndpointsSetCacheHeadersWithoutCookies() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> cats = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/catalog/categories")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(cats.statusCode()).isEqualTo(200);
        assertThat(cats.headers().firstValue("Cache-Control").orElse(""))
                .contains("max-age=60")
                .contains("public");
        assertThat(cats.headers().firstValue("Set-Cookie")).isEmpty();
        JsonNode tree = json.readTree(cats.body());
        assertThat(tree.get(0).get("id").asString()).isEqualTo("100");
        assertThat(tree.get(0).get("children").get(0).get("slug").asString()).isEqualTo("drinkware");

        HttpResponse<String> res = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/catalog/search?q=anything&attr=501:1&sort=price_asc"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        assertThat(res.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(res.headers().firstValue("Set-Cookie")).isEmpty();

        HttpResponse<String> bad = http.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/catalog/search?attr=oops"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(bad.statusCode()).isEqualTo(400);

        HttpResponse<String> health = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + managementPort + "/actuator/health"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(health.body()).contains("\"status\":\"UP\"");
    }

    @Test
    void homeFloorsConfiguredInAdminAppearOnTheBuyerHome() throws Exception {
        catalog.put(93011, 9301, "Glass Water Bottle", 11, "Clear", 6, "18.00", true, "ACTIVE");
        productChanged(93011, 9301);
        await().atMost(Duration.ofSeconds(20))
                .until(() -> query("bottle", null, null, null).total() == 1);

        Browser admin = new Browser();
        assertThat(admin.get("/api/admin/v1/cms/home/floors").statusCode()).isEqualTo(401);
        loginAdmin(admin);

        // 不安全的链接被拒
        HttpResponse<String> evil = admin.send(
                "POST",
                "/api/admin/v1/cms/home/floors",
                "{\"type\":\"BANNER\",\"content\":{\"items\":[{\"image\":\"https://img.example.test/b.jpg\",\"alt\":\"Sale\",\"link\":\"javascript:alert(1)\"}]}}");
        assertThat(evil.statusCode()).isEqualTo(400);
        assertThat(json.readTree(evil.body()).get("code").asString()).isEqualTo("CMS_FLOOR_CONTENT_INVALID");

        JsonNode banner = json.readTree(admin.send(
                        "POST",
                        "/api/admin/v1/cms/home/floors",
                        "{\"type\":\"BANNER\",\"title\":\"Hero\",\"content\":{\"items\":[{\"image\":\"https://img.example.test/b.jpg\",\"alt\":\"Fall sale\",\"link\":\"/c/kitchen-100\"}]}}")
                .body());
        assertThat(banner.get("status").asString()).isEqualTo("DRAFT");
        JsonNode products = json.readTree(admin.send(
                        "POST",
                        "/api/admin/v1/cms/home/floors",
                        "{\"type\":\"PRODUCT_LIST\",\"title\":\"Picks\",\"content\":{\"productIds\":[\"93011\",\"404\"]}}")
                .body());
        JsonNode cats = json.readTree(admin.send(
                        "POST",
                        "/api/admin/v1/cms/home/floors",
                        "{\"type\":\"CATEGORY_ENTRY\",\"title\":\"Shop by category\",\"content\":{\"categoryIds\":[101,102]}}")
                .body());
        JsonNode future = json.readTree(admin.send(
                        "POST",
                        "/api/admin/v1/cms/home/floors",
                        "{\"type\":\"PRODUCT_LIST\",\"title\":\"Later\",\"startAt\":\"2099-01-01T00:00:00Z\",\"content\":{\"query\":{\"keyword\":\"bottle\"},\"limit\":4}}")
                .body());

        // 编辑：version 乐观锁
        HttpResponse<String> edited = admin.send(
                "PUT",
                "/api/admin/v1/cms/home/floors/" + products.get("id").asString(),
                "{\"type\":\"PRODUCT_LIST\",\"title\":\"Top picks\",\"version\":0,\"content\":{\"productIds\":[\"93011\",\"404\"]}}");
        assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
        HttpResponse<String> stale = admin.send(
                "PUT",
                "/api/admin/v1/cms/home/floors/" + products.get("id").asString(),
                "{\"type\":\"PRODUCT_LIST\",\"title\":\"Stale\",\"version\":0,\"content\":{\"productIds\":[\"93011\"]}}");
        assertThat(stale.statusCode()).isEqualTo(409);

        for (JsonNode f : List.of(banner, cats, future)) {
            assertThat(admin.send(
                                    "POST",
                                    "/api/admin/v1/cms/home/floors/"
                                            + f.get("id").asString() + "/publish",
                                    "{\"version\":0}")
                            .statusCode())
                    .isEqualTo(204);
        }
        assertThat(admin.send(
                                "POST",
                                "/api/admin/v1/cms/home/floors/"
                                        + products.get("id").asString() + "/publish",
                                "{\"version\":1}")
                        .statusCode())
                .isEqualTo(204);
        // 已发布的不能再发布
        assertThat(admin.send(
                                "POST",
                                "/api/admin/v1/cms/home/floors/"
                                        + banner.get("id").asString() + "/publish",
                                "{\"version\":1}")
                        .statusCode())
                .isEqualTo(422);
        // 排序：商品楼层放到最前
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/cms/home/floors/order",
                                "{\"page\":\"HOME\",\"floorIds\":[\""
                                        + products.get("id").asString() + "\"]}")
                        .statusCode())
                .isEqualTo(204);

        JsonNode list = json.readTree(admin.get("/api/admin/v1/cms/home/floors").body());
        assertThat(list.size()).isEqualTo(4);
        assertThat(list.get(0).get("title").asString()).isEqualTo("Top picks");

        JsonNode preview = json.readTree(admin.get("/api/admin/v1/cms/home/preview?at=2099-06-01T00:00:00Z")
                .body());
        assertThat(preview.get("floors").toString()).contains("Later");

        HttpResponse<String> homeRes = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/catalog/home"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(homeRes.headers().firstValue("Cache-Control").orElse("")).contains("max-age=60");
        assertThat(homeRes.headers().firstValue("Set-Cookie")).isEmpty();
        JsonNode floors = json.readTree(homeRes.body()).get("floors");
        assertThat(floors.size()).isEqualTo(3);
        assertThat(floors.get(0).get("type").asString()).isEqualTo("PRODUCT_LIST");
        assertThat(floors.get(0).get("items").size()).isEqualTo(1);
        assertThat(floors.get(0).get("items").get(0).get("productId").asString())
                .isEqualTo("93011");
        assertThat(floors.get(0)
                        .get("items")
                        .get(0)
                        .get("minPrice")
                        .get("amount")
                        .asString())
                .isEqualTo("18.00");
        assertThat(floors.get(1).get("banners").get(0).get("link").asString()).isEqualTo("/c/kitchen-100");
        assertThat(floors.get(2).get("categories").get(1).get("name").asString())
                .isEqualTo("Cookware");

        // 下线后买家首页不再出现（缓存在变更时失效）
        assertThat(admin.send(
                                "POST",
                                "/api/admin/v1/cms/home/floors/"
                                        + banner.get("id").asString() + "/offline",
                                "{\"version\":1}")
                        .statusCode())
                .isEqualTo(204);
        HomeApi.HomeView after = home.getHome("HOME");
        assertThat(after.floors()).noneMatch(f -> f.type() == FloorType.BANNER);

        // 索引运维接口（system:config）
        JsonNode status = json.readTree(admin.get("/api/admin/v1/search/index").body());
        assertThat(status.get("available").asBoolean()).isTrue();
        assertThat(admin.send("POST", "/api/admin/v1/search/index/products/93011/reindex", null)
                        .statusCode())
                .isEqualTo(204);
    }

    /**
     * 全站顶部公告（变更 iteration-5 #1044）：后台配了并发布，买家站点设置里才带出；停用后为 null，买家站不显示公告条。
     * 公告借用首页配置接口（页面 SITE），但不是首页楼层。
     */
    @Test
    void siteAnnouncementConfiguredInAdminIsServedWithSiteSettingsUntilTurnedOff() throws Exception {
        Browser admin = new Browser();
        loginAdmin(admin);
        Browser buyer = new Browser();
        assertThat(json.readTree(buyer.get("/api/buyer/v1/site/settings").body())
                        .get("announcement")
                        .isNull())
                .isTrue();

        // 公告只能放在 SITE；文字超长、链接不安全被拒
        for (String bad : List.of(
                "{\"page\":\"HOME\",\"type\":\"ANNOUNCEMENT\",\"content\":{\"text\":\"x\"}}",
                "{\"page\":\"SITE\",\"type\":\"BANNER\",\"content\":{\"items\":[{\"image\":\"https://img.example.test/b.jpg\",\"alt\":\"a\"}]}}",
                "{\"page\":\"SITE\",\"type\":\"ANNOUNCEMENT\",\"content\":{\"text\":\"" + "字".repeat(81) + "\"}}",
                "{\"page\":\"SITE\",\"type\":\"ANNOUNCEMENT\",\"content\":{\"text\":\"x\",\"link\":\"javascript:alert(1)\"}}")) {
            assertThat(admin.send("POST", "/api/admin/v1/cms/home/floors", bad).statusCode())
                    .isEqualTo(400);
        }

        JsonNode created = json.readTree(admin.send(
                        "POST",
                        "/api/admin/v1/cms/home/floors",
                        "{\"page\":\"SITE\",\"type\":\"ANNOUNCEMENT\",\"content\":{\"text\":\" 春节期间照常发货 \",\"link\":\"/help/shipping\"}}")
                .body());
        assertThat(created.get("status").asString()).isEqualTo("DRAFT");
        String id = created.get("id").asString();
        // 草稿不对买家生效
        assertThat(json.readTree(buyer.get("/api/buyer/v1/site/settings").body())
                        .get("announcement")
                        .isNull())
                .isTrue();

        assertThat(admin.send("POST", "/api/admin/v1/cms/home/floors/" + id + "/publish", "{\"version\":0}")
                        .statusCode())
                .isEqualTo(204);
        JsonNode shown =
                json.readTree(buyer.get("/api/buyer/v1/site/settings").body()).get("announcement");
        assertThat(shown.get("text").asString()).isEqualTo("春节期间照常发货");
        assertThat(shown.get("link").asString()).isEqualTo("/help/shipping");
        // 后台按页面查得到它；它不是首页楼层
        JsonNode listed = json.readTree(
                admin.get("/api/admin/v1/cms/home/floors?page=SITE").body());
        // 同页还可能有首屏文案（另一条用例），只看公告
        assertThat(listed.valueStream()
                        .filter(f -> "ANNOUNCEMENT".equals(f.get("type").asString()))
                        .count())
                .isEqualTo(1);
        assertThat(home.getHome("HOME").floors()).noneMatch(f -> f.type() == FloorType.ANNOUNCEMENT);

        // 已发布的修改后立即生效
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/cms/home/floors/" + id,
                                "{\"page\":\"SITE\",\"type\":\"ANNOUNCEMENT\",\"version\":1,\"content\":{\"text\":\"年货节进行中\"}}")
                        .statusCode())
                .isEqualTo(200);
        JsonNode changed =
                json.readTree(buyer.get("/api/buyer/v1/site/settings").body()).get("announcement");
        assertThat(changed.get("text").asString()).isEqualTo("年货节进行中");
        assertThat(changed.get("link").isNull()).isTrue();

        // 停用后不再下发
        assertThat(admin.send("POST", "/api/admin/v1/cms/home/floors/" + id + "/offline", "{\"version\":2}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(json.readTree(buyer.get("/api/buyer/v1/site/settings").body())
                        .get("announcement")
                        .isNull())
                .isTrue();
    }

    /** 首页首屏文案（变更 iteration-5 #1045）：后台配了并发布，买家首页接口的 hero 才带出；停用后为 null，买家站用内置文案。 */
    @Test
    void homeHeroConfiguredInAdminIsServedWithTheBuyerHomeUntilTurnedOff() throws Exception {
        Browser admin = new Browser();
        loginAdmin(admin);
        Browser buyer = new Browser();
        assertThat(json.readTree(buyer.get("/api/buyer/v1/catalog/home").body())
                        .get("hero")
                        .isNull())
                .isTrue();
        // 标题第一行必填；只能放在 SITE
        for (String bad : List.of(
                "{\"page\":\"SITE\",\"type\":\"HERO\",\"content\":{\"body\":\"x\"}}",
                "{\"page\":\"HOME\",\"type\":\"HERO\",\"content\":{\"titleLine1\":\"x\"}}")) {
            assertThat(admin.send("POST", "/api/admin/v1/cms/home/floors", bad).statusCode())
                    .isEqualTo(400);
        }
        String id = json.readTree(admin.send(
                                "POST",
                                "/api/admin/v1/cms/home/floors",
                                "{\"page\":\"SITE\",\"type\":\"HERO\",\"content\":{\"titleLine1\":\"把日子，\",\"titleLine2\":\"过得更顺手。\",\"ctaLink\":\"/c\"}}")
                        .body())
                .get("id")
                .asString();
        assertThat(admin.send("POST", "/api/admin/v1/cms/home/floors/" + id + "/publish", "{\"version\":0}")
                        .statusCode())
                .isEqualTo(204);
        JsonNode hero =
                json.readTree(buyer.get("/api/buyer/v1/catalog/home").body()).get("hero");
        assertThat(hero.get("titleLine1").asString()).isEqualTo("把日子，");
        assertThat(hero.get("titleLine2").asString()).isEqualTo("过得更顺手。");
        assertThat(hero.get("ctaLink").asString()).isEqualTo("/c");
        assertThat(hero.get("body").isNull()).isTrue();
        assertThat(admin.send("POST", "/api/admin/v1/cms/home/floors/" + id + "/offline", "{\"version\":1}")
                        .statusCode())
                .isEqualTo(204);
        assertThat(json.readTree(buyer.get("/api/buyer/v1/catalog/home").body())
                        .get("hero")
                        .isNull())
                .isTrue();
    }

    @Autowired
    HomeApi home;

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    /** 已登录管理员的 Cookie：首次登录要绑定 TOTP，同一账号不能再走一遍，后面的用例直接沿用这次会话。 */
    private static CookieManager adminSession;

    void loginAdmin(Browser admin) throws Exception {
        if (adminSession != null) {
            for (URI u : adminSession.getCookieStore().getURIs()) {
                adminSession
                        .getCookieStore()
                        .get(u)
                        .forEach(c -> admin.cookies.getCookieStore().add(u, c));
            }
            return;
        }
        JsonNode first = json.readTree(admin.send(
                        "POST",
                        "/api/admin/v1/auth/login",
                        "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}")
                .body());
        HttpResponse<String> enrolled = admin.send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        adminSession = admin.cookies;
    }

    /** 带 Cookie 与 XSRF 请求头的浏览器。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .method(
                                    method,
                                    body == null
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }
    }
}
