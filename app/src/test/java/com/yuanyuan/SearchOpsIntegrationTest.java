package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.config.api.ConfigAdminApi;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.search.api.SearchApi;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.api.SearchApi.SearchQuery;
import com.yuanyuan.search.api.SearchApi.SearchResultView;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SearchOpsAdminApi;
import com.yuanyuan.search.api.SearchOpsAdminApi.HotTermView;
import com.yuanyuan.search.api.SearchOpsAdminApi.QueryStatView;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveHotTermCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveSuggestTermCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveSynonymCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveTermRuleCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SuggestTermView;
import com.yuanyuan.search.api.SearchOpsAdminApi.SynonymView;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.api.TermAction;
import com.yuanyuan.search.application.HotTermSynthesizer;
import com.yuanyuan.search.application.IndexRebuildService;
import com.yuanyuan.search.application.SearchCatalogSource;
import com.yuanyuan.search.application.SitemapService;
import com.yuanyuan.search.infrastructure.OpenSearchBreaker;
import com.yuanyuan.search.infrastructure.SitemapEntryMapper;
import com.yuanyuan.search.infrastructure.SitemapEntryRow;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 切片 U2 搜索运营端到端（MySQL + Redis + OpenSearch 容器，商品数据源用内存替身）：同义词写入分析器、干预规则、联想与热搜、查询统计与报表、
 * 降级（强制开关、OpenSearch 真的不可达时熔断）、sitemap。OpenSearch 容器与其他测试类共用，开始与结束都清掉本类写入的索引。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.search.query-stat.flush-interval=PT1H",
            "shop.search.breaker.minimum-calls=3",
            "shop.search.breaker.open-wait=PT1H",
            "shop.buyer.base-url=https://www.example.test"
        })
@ActiveProfiles({"web", "test"})
class SearchOpsIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        @Bean
        static DynamicPropertyRegistrar opensearch() {
            return OpenSearchTestContainer.registrar();
        }

        @Bean
        Catalog fakeCatalog() {
            return new Catalog();
        }

        @Bean
        @Primary
        SearchCatalogSource testCatalogSource(Catalog f) {
            return f;
        }

        @Bean
        @Primary
        PriceQueryApi testPriceQueryApi(Catalog f) {
            return f.prices;
        }

        @Bean
        @Primary
        StockQueryApi testStockQueryApi(Catalog f) {
            return f.stocks;
        }
    }

    /** 内存商品；降级候选按标题词前缀匹配（真实 SQL 见 SearchChainIntegrationTest）。 */
    static class Catalog extends SearchCmsIntegrationTest.FakeCatalog {
        final java.util.Map<Long, List<Long>> families = new ConcurrentHashMap<>();

        @Override
        public List<Long> productIdsOfFamily(long familyId) {
            return products.values().stream()
                    .filter(p -> p.familyId() == familyId)
                    .map(ProductForIndex::productId)
                    .toList();
        }

        @Override
        public List<Long> searchCandidates(String keyword, Collection<Long> backend, int limit) {
            return products.values().stream()
                    .filter(p -> keyword == null
                            || List.of(p.title().toLowerCase().split(" ")).stream()
                                    .anyMatch(w -> w.startsWith(keyword.toLowerCase())))
                    .filter(p -> backend == null || p.categoryPath().stream().anyMatch(backend::contains))
                    .map(ProductForIndex::productId)
                    .limit(limit)
                    .toList();
        }
    }

    @MockitoBean
    ObjectStorage storage;

    @Autowired
    Catalog catalog;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    SearchApi search;

    @Autowired
    SearchOpsAdminApi ops;

    @Autowired
    IndexRebuildService rebuild;

    @Autowired
    HotTermSynthesizer hot;

    @Autowired
    SitemapService sitemap;

    @Autowired
    SitemapEntryMapper sitemapEntries;

    @Autowired
    OpenSearchBreaker breaker;

    @Autowired
    ConfigAdminApi config;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    org.springframework.context.ApplicationContext context;

    @LocalServerPort
    int port;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeAll
    static void cleanIndicesBefore() throws Exception {
        deleteIndices();
    }

    @AfterAll
    static void cleanIndicesAfter() throws Exception {
        deleteIndices();
    }

    static void deleteIndices() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        for (String index : List.of("item_v*", "suggest_term")) {
            client.send(
                    HttpRequest.newBuilder(URI.create(OpenSearchTestContainer.url() + "/" + index))
                            .DELETE()
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
        }
    }

    @BeforeEach
    void seed() {
        synchronized (catalog.categories) {
            if (catalog.categories.isEmpty()) {
                catalog.categories.add(new SearchCatalogSource.FrontendCategory(
                        100, null, "Kitchen", "kitchen", null, 1, List.of(1L)));
                catalog.categories.add(new SearchCatalogSource.FrontendCategory(
                        101, 100L, "Drinkware", "drinkware", null, 1, List.of(11L)));
            }
        }
        breaker.reset();
    }

    void changed(long productId, long familyId) {
        tx.executeWithoutResult(s -> publisher.publishEvent(new ProductChanged(
                DomainEvent.newEventId(),
                String.valueOf(productId),
                Instant.now(),
                productId,
                familyId,
                ProductChangeType.EDITED,
                1)));
    }

    /** 建商品并等它进索引。 */
    void product(long productId, long familyId, String title, String price) {
        catalog.put(productId, familyId, title, 11, "Red", 1, price, true, "ACTIVE");
        changed(productId, familyId);
    }

    void awaitIndexed(String keyword, long productId) {
        await().atMost(Duration.ofSeconds(30)).until(() -> ids(query(keyword)).contains(productId));
    }

    SearchResultView query(String keyword) {
        return search.search(new SearchQuery(keyword, null, null, null, null, null, false, null, null, null, 1, 24));
    }

    static List<Long> ids(SearchResultView r) {
        return r.items().stream().map(ItemCardView::productId).toList();
    }

    SaveTermRuleCommand rule(String q, TermAction a, List<Long> products, String url) {
        return new SaveTermRuleCommand(null, null, q, a, products, url, null, null, null, null, null, "ACTIVE", 1L);
    }

    JsonNode get(String path) throws Exception {
        HttpResponse<String> r = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(path + " → " + r.body()).isBetween(200, 299);
        return r.body().isEmpty() ? null : json.readTree(r.body());
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    @Test
    void synonymsReachTheAnalyzerThroughARebuild() throws Exception {
        product(61001, 6100, "Plush Sofa Bed", "199.00");
        awaitIndexed("sofa", 61001L);
        assertThat(query("couch").total()).isZero();
        assertThat(ops.listSynonyms()).extracting(SynonymView::terms).contains("tumbler, travel mug");

        SynonymView saved = ops.saveSynonym(new SaveSynonymCommand(null, null, "Sofa,  Couch", "ACTIVE", 1L));
        assertThat(saved.terms()).isEqualTo("sofa, couch");
        assertThatThrownBy(() -> ops.saveSynonym(
                        new SaveSynonymCommand(null, null, "couch, sofa, couch, sofa => bed", "ACTIVE", 1L)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ops.saveSynonym(new SaveSynonymCommand(null, null, "sofa, couch", "ACTIVE", 1L)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_OPS_DUPLICATE.code()));

        Thread.sleep(1100); // 索引名精确到秒
        assertThat(rebuild.rebuildIfIdle()).isPresent();
        assertThat(ids(query("couch"))).contains(61001L);

        // 乐观锁：旧版本冲突
        ops.saveSynonym(new SaveSynonymCommand(saved.id(), saved.version(), saved.terms(), "OFFLINE", 1L));
        assertThatThrownBy(() -> ops.saveSynonym(
                        new SaveSynonymCommand(saved.id(), saved.version(), saved.terms(), "ACTIVE", 1L)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_OPS_CONFLICT.code()));
    }

    @Test
    void termRulesPinHideRedirectAndBoost() {
        product(62001, 6201, "Harbor Lantern Classic", "10.00");
        product(62002, 6202, "Harbor Lantern Deluxe", "20.00");
        product(62003, 6203, "Harbor Lantern Mini", "30.00");
        await().atMost(Duration.ofSeconds(30))
                .until(() -> query("harbor lantern").total() == 3);

        // 置顶：按配置顺序排最前，翻页不重复
        ops.saveTermRule(rule("Harbor  Lantern", TermAction.PIN, List.of(62003L), null));
        SearchResultView pinned = search.search(
                new SearchQuery("harbor lantern", null, null, null, null, null, false, null, null, null, 1, 2));
        assertThat(pinned.items().getFirst().productId()).isEqualTo(62003);
        assertThat(pinned.total()).isEqualTo(3);
        SearchResultView page2 = search.search(
                new SearchQuery("harbor lantern", null, null, null, null, null, false, null, null, null, 2, 2));
        assertThat(ids(page2)).hasSize(1).doesNotContain(62003L);
        assertThat(ids(page2)).doesNotContainAnyElementsOf(ids(pinned));
        // 每页条数不超过置顶数：自然结果取 0 条（查询仍要拿 total）
        SearchResultView onlyPinned = search.search(
                new SearchQuery("harbor lantern", null, null, null, null, null, false, null, null, null, 1, 1));
        assertThat(ids(onlyPinned)).containsExactly(62003L);
        assertThat(onlyPinned.total()).isEqualTo(3);
        // 显式排序不受置顶影响
        SearchResultView byPrice = search.search(new SearchQuery(
                "harbor lantern", null, null, null, null, null, false, null, null, SortType.PRICE_ASC, 1, 24));
        assertThat(ids(byPrice)).containsExactly(62001L, 62002L, 62003L);

        // 同一词同一动作只能有一条启用的规则
        assertThatThrownBy(() -> ops.saveTermRule(rule("harbor lantern", TermAction.PIN, List.of(62001L), null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_OPS_DUPLICATE.code()));

        // 按款隐藏
        ops.saveTermRule(rule("harbor lantern", TermAction.BLOCK, List.of(62002L), null));
        assertThat(ids(query("harbor lantern"))).containsExactly(62003L, 62001L);
        assertThat(ids(query("lantern"))).contains(62002L);

        // 提权：不写入规则时 Classic 与 Deluxe 分数相近，提权的款排到自然结果最前
        product(62011, 6211, "Quay Kettle Alpha", "10.00");
        product(62012, 6212, "Quay Kettle Beta", "10.00");
        await().atMost(Duration.ofSeconds(30)).until(() -> query("quay kettle").total() == 2);
        ops.saveTermRule(new SaveTermRuleCommand(
                null,
                null,
                "quay kettle",
                TermAction.BOOST,
                null,
                null,
                "family_id",
                "6212",
                new BigDecimal("5"),
                null,
                null,
                "ACTIVE",
                1L));
        assertThat(ids(query("quay kettle"))).containsExactly(62012L, 62011L);
        ops.saveTermRule(new SaveTermRuleCommand(
                null,
                null,
                "quay kettle",
                TermAction.BURY,
                null,
                null,
                "family_id",
                "6212",
                new BigDecimal("0.01"),
                null,
                null,
                "ACTIVE",
                1L));
        assertThat(ids(query("quay kettle")).getFirst()).isEqualTo(62011L);

        // 跳转与整词屏蔽不查索引
        ops.saveTermRule(rule("lantern sale", TermAction.REDIRECT, null, "/c/drinkware-101"));
        assertThat(query("Lantern Sale").redirectUrl()).isEqualTo("/c/drinkware-101");
        assertThatThrownBy(() -> ops.saveTermRule(rule("evil", TermAction.REDIRECT, null, "https://evil.example")))
                .isInstanceOf(BizException.class);
        ops.saveTermRule(rule("harbor blocked lantern", TermAction.BLOCK, null, null));
        SearchResultView blocked = query("harbor blocked lantern");
        assertThat(blocked.total()).isZero();
        assertThat(blocked.relaxedQuery()).isFalse();
    }

    @Test
    void suggestMergesOperatorTermsCategoriesAndTitles() throws Exception {
        product(63001, 6300, "Velvet Throw Pillow", "15.00");
        awaitIndexed("velvet", 63001L);
        SuggestTermView added = ops.saveSuggestTerm(
                new SaveSuggestTermCommand(null, null, "velvet sale", "ADD", 101L, 500, "ACTIVE", 1L));
        ops.saveSuggestTerm(new SaveSuggestTermCommand(null, null, "velvet hidden", "HIDE", null, 1, "ACTIVE", 1L));
        product(63002, 6301, "Velvet Hidden", "15.00");
        awaitIndexed("hidden", 63002L);
        ops.syncSuggestTerms();

        JsonNode body = get("/api/buyer/v1/catalog/search/suggest?q=vel&limit=8");
        List<String> texts = new ArrayList<>();
        body.get("items").forEach(i -> texts.add(i.get("text").asString()));
        // 运营词在前且带直达类目，标题联想在后，隐藏词不出现
        assertThat(texts.getFirst()).isEqualToIgnoringCase("velvet sale");
        assertThat(body.get("items").get(0).get("targetCategoryId").asString()).isEqualTo("101");
        assertThat(body.get("items").get(0).get("targetCategoryName").asString())
                .isEqualTo("Drinkware");
        assertThat(texts).contains("Velvet Throw Pillow");
        assertThat(texts).noneMatch(t -> t.equalsIgnoreCase("velvet hidden"));
        // 类目名与标题分词片段
        List<String> categoryTexts = new ArrayList<>();
        get("/api/buyer/v1/catalog/search/suggest?q=drink")
                .get("items")
                .forEach(i -> categoryTexts.add(i.get("text").asString()));
        assertThat(categoryTexts).contains("Drinkware");
        List<String> tails = new ArrayList<>();
        get("/api/buyer/v1/catalog/search/suggest?q=pillow")
                .get("items")
                .forEach(i -> tails.add(i.get("text").asString()));
        assertThat(tails).contains("Pillow");

        // 下线后同步：suggest_term 不再有这个词
        ops.saveSuggestTerm(
                new SaveSuggestTermCommand(added.id(), added.version(), added.term(), "ADD", 101L, 500, "OFFLINE", 1L));
        ops.syncSuggestTerms();
        List<String> after = new ArrayList<>();
        get("/api/buyer/v1/catalog/search/suggest?q=velvet+s")
                .get("items")
                .forEach(i -> after.add(i.get("text").asString()));
        assertThat(after).doesNotContain("velvet sale");

        // 可缓存、不下发 Cookie
        HttpResponse<String> raw = http.send(
                HttpRequest.newBuilder(
                                URI.create("http://localhost:" + port + "/api/buyer/v1/catalog/search/suggest?q=v"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(raw.headers().firstValue("Cache-Control").orElse("")).contains("public");
        assertThat(raw.headers().firstValue("Set-Cookie")).isEmpty();
    }

    @Test
    void queryStatsFeedTheReportAndHotTermsWithoutPersonalData() throws Exception {
        product(64001, 6400, "Cedar Candle Set", "25.00");
        awaitIndexed("cedar", 64001L);
        // 接口层：搜索、点击、零结果、疑似个人信息
        for (int i = 0; i < 25; i++) {
            get("/api/buyer/v1/catalog/search?q=Cedar+Candle");
        }
        get("/api/buyer/v1/catalog/search/click?q=cedar+candle");
        get("/api/buyer/v1/catalog/search?q=" + enc("no such thing zzzqqq"));
        get("/api/buyer/v1/catalog/search?q=" + enc("jane.doe@example.com"));
        get("/api/buyer/v1/catalog/search?q=" + enc("(415) 555-0123"));
        // 翻页与筛选不计
        get("/api/buyer/v1/catalog/search?q=cedar+candle&page=2");
        get("/api/buyer/v1/catalog/search?q=cedar+candle&inStock=true");
        flushStats();

        LocalDate today = LocalDate.now(ZoneId.of("America/Los_Angeles"));
        List<QueryStatView> zero = ops.queryReport(today.minusDays(1), today, true, new PageQuery(1, 20))
                .items();
        assertThat(zero).extracting(QueryStatView::query).contains("no such thing zzzqqq");
        List<QueryStatView> all = ops.queryReport(today.minusDays(1), today, false, new PageQuery(1, 100))
                .items();
        QueryStatView cedar = all.stream()
                .filter(s -> s.query().equals("cedar candle"))
                .findFirst()
                .orElseThrow();
        assertThat(cedar.searchCount()).isEqualTo(25);
        assertThat(cedar.zeroResultCount()).isZero();
        assertThat(cedar.clickCount()).isEqualTo(1);
        // 表里没有任何个人信息形态的词，也没有 buyer_id 列
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM search_query_stat WHERE query LIKE '%@%' OR query LIKE '%555%'",
                        Long.class))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = 'search_query_stat' AND column_name LIKE '%buyer%'",
                        Long.class))
                .isZero();

        // 统计合成热搜：高频词进榜，零结果词不进；运营手工词排前；屏蔽词剔除；运营下线后重算不恢复
        HotTermView manual =
                ops.saveHotTerm(new SaveHotTermCommand(null, null, "Gift Cards", 1, null, null, "ACTIVE", 1L));
        assertThat(manual.term()).isEqualTo("gift cards");
        hot.synthesize();
        assertThat(search.hotTerms(10)).containsSubsequence("gift cards", "cedar candle");
        assertThat(search.hotTerms(10)).doesNotContain("no such thing zzzqqq");
        assertThat(get("/api/buyer/v1/catalog/search/hot").toString()).contains("cedar candle");
        HotTermView stat = ops.listHotTerms().stream()
                .filter(h -> h.term().equals("cedar candle"))
                .findFirst()
                .orElseThrow();
        assertThat(stat.source()).isEqualTo("STAT");
        ops.saveHotTerm(new SaveHotTermCommand(stat.id(), stat.version(), stat.term(), 0, null, null, "OFFLINE", 1L));
        hot.synthesize();
        assertThat(search.hotTerms(10)).doesNotContain("cedar candle");
        assertThat(ops.listHotTerms().stream()
                        .filter(h -> h.term().equals("cedar candle"))
                        .findFirst()
                        .orElseThrow()
                        .status())
                .isEqualTo("OFFLINE");

        ops.saveHotTerm(
                new SaveHotTermCommand(manual.id(), manual.version(), manual.term(), 1, null, null, "ACTIVE", 1L));
        ops.saveTermRule(rule("gift cards", TermAction.BLOCK, null, null));
        await().atMost(Duration.ofSeconds(70)).until(() -> !search.hotTerms(10).contains("gift cards"));

        hot.purgeStats();
    }

    /** QueryStatRecorder 包内可见：经 Spring 取到后反射调用（测试把定时刷盘设成 1 小时）。 */
    void flushStats() throws Exception {
        Object recorder = context.getBean(Class.forName("com.yuanyuan.search.application.QueryStatRecorder"));
        var flush = recorder.getClass().getDeclaredMethod("flush");
        flush.setAccessible(true);
        flush.invoke(recorder);
    }

    @Test
    void forcedDegradationServesCardsFromMysqlAndHidesFacets() throws Exception {
        product(65001, 6500, "Maple Cutting Board", "40.00");
        awaitIndexed("maple", 65001L);
        ConfigAdminApi.FeatureFlagView flag = config.listFlags().stream()
                .filter(f -> f.key().equals("search.force-degraded"))
                .findFirst()
                .orElseThrow();
        var change =
                config.updateFlag(new ConfigAdminApi.UpdateFlagCommand(flag.key(), true, null, flag.version(), 1L));
        try {
            JsonNode body = get("/api/buyer/v1/catalog/search?q=cutting");
            assertThat(body.get("degraded").asBoolean()).isTrue();
            assertThat(body.get("facets")).isEmpty();
            assertThat(body.get("items").get(0).get("productId").asString()).isEqualTo("65001");
            assertThat(body.get("items").get(0).get("minPrice").get("amount").asString())
                    .isEqualTo("40.00");
            // 联想返回空而不是报错
            assertThat(get("/api/buyer/v1/catalog/search/suggest?q=maple").get("items"))
                    .isEmpty();
            assertThat(ops.status().forcedDegraded()).isTrue();
        } finally {
            config.updateFlag(new ConfigAdminApi.UpdateFlagCommand(flag.key(), false, null, change.version(), 1L));
        }
        assertThat(get("/api/buyer/v1/catalog/search?q=maple").get("degraded").asBoolean())
                .isFalse();
    }

    @Test
    void breakerOpensWhenQueriesFailAndFallsBack() throws Exception {
        product(66001, 6600, "Birch Serving Tray", "35.00");
        awaitIndexed("birch", 66001L);
        // 查询连续失败（这里用会抛错的查询替代真的停容器：容器与其他测试共用）；先清掉等待索引时累积的成功次数
        breaker.reset();
        Supplier<Object> failing = () -> {
            throw new com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException("down");
        };
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> breaker.call(failing)).isInstanceOf(RuntimeException.class);
        }
        assertThat(breaker.state()).isEqualTo("OPEN");
        JsonNode body = get("/api/buyer/v1/catalog/search?q=birch");
        assertThat(body.get("degraded").asBoolean()).isTrue();
        assertThat(body.get("items").get(0).get("productId").asString()).isEqualTo("66001");
        assertThat(get("/api/buyer/v1/catalog/search/suggest?q=birch").get("items"))
                .isEmpty();
        assertThat(ops.status().breakerState()).isEqualTo("OPEN");
        // 指标（告警 shop-search-degraded 用）
        var registry = context.getBean(io.micrometer.core.instrument.MeterRegistry.class);
        assertThat(registry.get("shop.search.breaker.state").gauge().value()).isEqualTo(2.0);
        assertThat(registry.get("shop.search.degraded")
                        .tag("reason", "unavailable")
                        .counter()
                        .count())
                .isGreaterThanOrEqualTo(1);
        breaker.reset();
        assertThat(get("/api/buyer/v1/catalog/search?q=birch").get("degraded").asBoolean())
                .isFalse();
    }

    @Test
    void sitemapFollowsEventsAndPublishes() throws Exception {
        java.util.Map<String, byte[]> files = new ConcurrentHashMap<>();
        Mockito.doAnswer(i -> {
                    files.put(i.getArgument(0), i.getArgument(2));
                    return null;
                })
                .when(storage)
                .put(anyString(), eq("application/xml"), Mockito.any());
        when(storage.get(anyString(), anyLong()))
                .thenAnswer(i -> Optional.ofNullable(files.get(i.getArgument(0, String.class))));

        product(67001, 6700, "Oak Shelf", "80.00");
        await().atMost(Duration.ofSeconds(30)).until(() -> sitemapEntries.selectById(6700L) != null);
        SitemapEntryRow row = sitemapEntries.selectById(6700L);
        assertThat(row.state).isEqualTo("ACTIVE");

        sitemap.generate();
        String index = new String(files.get("sitemap/index.xml"), StandardCharsets.UTF_8);
        assertThat(index).contains("https://www.example.test/sitemap-products-1.xml");
        String products = new String(files.get("sitemap/products-1.xml"), StandardCharsets.UTF_8);
        assertThat(products).contains("https://www.example.test/p/oak-shelf-6700");

        // 买家站回源接口：白名单之外 404
        HttpResponse<String> xml = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/buyer/v1/catalog/sitemaps/index"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(xml.statusCode()).isEqualTo(200);
        assertThat(xml.headers().firstValue("Content-Type").orElse("")).contains("xml");
        assertThat(xml.headers().firstValue("Set-Cookie")).isEmpty();
        assertThat(http.send(
                                HttpRequest.newBuilder(URI.create(
                                                "http://localhost:" + port + "/api/buyer/v1/catalog/sitemaps/secrets"))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.discarding())
                        .statusCode())
                .isEqualTo(404);
        assertThat(ops.status().sitemapPublished()).isTrue();

        // 停产：保留并标记；封禁：移除
        catalog.put(67001, 6700, "Oak Shelf", 11, "Red", 1, "80.00", true, "RETIRED");
        changed(67001, 6700);
        await().atMost(Duration.ofSeconds(30)).until(() -> "RETIRED".equals(sitemapEntries.selectById(6700L).state));
        assertThat(sitemapEntries.selectById(6700L).retiredAt).isNotNull();
        sitemap.reconcile();
        assertThat(sitemapEntries.selectById(6700L)).isNotNull();
        catalog.put(67001, 6700, "Oak Shelf", 11, "Red", 1, "80.00", true, "BLOCKED");
        changed(67001, 6700);
        await().atMost(Duration.ofSeconds(30)).until(() -> sitemapEntries.selectById(6700L) == null);

        // 事件丢失：每日校正补回
        catalog.put(67002, 6701, "Pine Shelf", 11, "Red", 1, "80.00", true, "ACTIVE");
        sitemap.reconcile();
        assertThat(sitemapEntries.selectById(6701L)).isNotNull();

        // 保留期满的停产款被清理
        jdbc.update(
                "UPDATE sitemap_entry SET state = 'RETIRED', retired_at = UTC_TIMESTAMP(3) - INTERVAL 91 DAY WHERE family_id = 6701");
        catalog.put(67002, 6701, "Pine Shelf", 11, "Red", 1, "80.00", true, "RETIRED");
        sitemap.reconcile();
        assertThat(sitemapEntries.selectById(6701L)).isNull();
    }
}
