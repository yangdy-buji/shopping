package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.selection.api.SelectionQueryApi;
import com.yuanyuan.selection.api.SelectionQueryApi.RecommendationView;
import com.yuanyuan.selection.application.PipelineRunner;
import com.yuanyuan.selection.infrastructure.PipelineRepository;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceQuoteApi;
import com.yuanyuan.supply.api.SupplyError;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 选品流水线（平台 SPI 计划 X2 验收，设计变更 platform-spi #616–#639），MySQL + Redis。AI 经真实网关（提示词按迁移登记的 SHA-256 核对、个人信息守卫、
 * 预算与审计）调 Claude 接入包，模型服务是进程内录制桩 {@link ClaudeApiStub}：按提示词给固定应答（聚类按请求里的信号行确定性分组）。货源是「内存供应商 +
 * 目录端口」的测试替身（{@link FakeCatalog}、{@link FakeQuotes}，实现 supply :: api 的两个接口；内存与人工供应商都没有目录端口，CJ 包未合并）。
 *
 * <ul>
 *   <li>{@code filteredCandidatesNotRecommended}：品牌词、毛利不足、库存不足的候选都不在当日列表里，filter_result 各有原因；
 *   <li>{@code catalogDownSkipsTopicOnly}：目录不可用的主题标 CATALOG_UNAVAILABLE，其他主题照常；
 *   <li>{@code reportVerifiesCitationsAndRecomputesCompetition}：报告只认带引用的竞品价格，代码按 AI 价格重算毛利；
 *   <li>{@code samePipelineInputIsReproducible}：同一业务日清空后重跑，候选、分数、排序完全相同；
 *   <li>{@code aiDownListStillProduced}：模型服务 500 → 规则聚类、列表照常有分数与测算，报告标「未生成」；
 *   <li>{@code rejectedTopicSuppressed30Days}：被驳回的主题 30 天内不进候选，到期恢复；
 *   <li>{@code batchClusteringResumesAfterBatchCompleted}：缺省批量聚类，等批次 → 轮询结束 → 继续到完成；
 *   <li>{@code twoHundredSignalsThirtyTopicsWithinTwoMinutes}：运行耗时。
 * </ul>
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SelectionPipelineIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final long SUPPLIER = 501;
    static final String UNVERIFIED_URL = "https://shop.example.org/unverified-listing";

    @DynamicPropertySource
    static void external(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:X2_TEST_ANTHROPIC_KEY");
        r.add("X2_TEST_ANTHROPIC_KEY", () -> "sk-ant-x2-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
    }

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
        @Primary
        SourceCatalogApi fakeCatalog() {
            return new FakeCatalog();
        }

        @Bean
        @Primary
        SourceQuoteApi fakeQuotes() {
            return new FakeQuotes();
        }
    }

    // ---------------------------------------------------------------- 货源替身

    /** 一件货源：标题、单价、库存、重量、尺寸。 */
    record Item(String id, String title, String cost, long stock) {}

    static final Map<String, Item> ITEMS = new LinkedHashMap<>();

    static void item(String id, String title, String cost, long stock) {
        ITEMS.put(id, new Item(id, title, cost, stock));
    }

    static {
        item("FAN-1", "Bladeless Portable Neck Fan", "6.00", 500);
        item("FAN-2", "Rechargeable Neck Fan 3 Speeds", "7.50", 120);
        item("FAN-3", "Hanging Neck Fan with LED Light", "5.00", 80);
        item("FAN-4", "Neck Fan Replacement Battery Pack", "3.00", 900);
        item("TUM-1", "Stanley Style Insulated Tumbler 40oz", "6.00", 300);
        item("TUM-2", "Insulated Tumbler 30oz with Lid", "6.00", 10);
        item("PET-1", "Cat Water Fountain 2L", "9.00", 400);
        for (int t = 0; t < 30; t++) {
            for (int k = 1; k <= 3; k++) {
                item("G" + t + "-" + k, "Generic gadget " + t + " model " + k, (4 + k) + ".00", 200);
            }
        }
    }

    static List<String> searchResults(String keyword) {
        String k = keyword.toLowerCase();
        if (k.contains("projector")) {
            throw new BizException(SupplyError.SUP_CATALOG_UNAVAILABLE);
        }
        if (k.contains("neck fan")) {
            return List.of("FAN-1", "FAN-2", "FAN-3", "FAN-4");
        }
        if (k.contains("tumbler")) {
            return List.of("TUM-1", "TUM-2");
        }
        if (k.contains("fountain")) {
            return List.of("PET-1");
        }
        Matcher m = Pattern.compile("trend gadget (\\d+)").matcher(k);
        if (m.find()) {
            String t = m.group(1);
            return List.of("G" + t + "-1", "G" + t + "-2", "G" + t + "-3");
        }
        return List.of();
    }

    static final class FakeCatalog implements SourceCatalogApi {
        @Override
        public SearchResult search(SearchCommand cmd) {
            List<SearchItem> out = new ArrayList<>();
            if (cmd.supplierId() == SUPPLIER) {
                for (String id : searchResults(cmd.keyword())) {
                    Item i = ITEMS.get(id);
                    out.add(new SearchItem(id, i.title(), "C1", Money.usd(i.cost()), 1, false));
                }
            }
            return new SearchResult(out, 1, false, false);
        }

        @Override
        public SourceProductView importProduct(ImportSourceProductCommand cmd) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SourceProductView importFromCatalog(long supplierId, String extProductId, long operatorId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SourceProductView getProduct(long sourceProductId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<SourceProductView> listProducts(Long supplierId, String curationStatus, int limit) {
            return List.of();
        }

        @Override
        public void approve(long sourceProductId, long operatorId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void reject(long sourceProductId, String note, long operatorId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CurationReport checks(long sourceProductId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markListed(long sourceProductId, long operatorId) {
            throw new UnsupportedOperationException();
        }
    }

    static final class FakeQuotes implements SourceQuoteApi {
        @Override
        public SourceProductDetail product(long supplierId, String extProductId) {
            Item i = ITEMS.get(extProductId);
            if (i == null) {
                throw new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND);
            }
            return new SourceProductDetail(
                    supplierId,
                    i.id(),
                    i.title(),
                    "C1",
                    List.of(URI.create("https://img.example.com/" + i.id() + ".jpg")),
                    List.of(new SourceVariantDetail(
                            i.id() + "-V1", "SKU-" + i.id(), Map.of(), Money.usd(i.cost()), 350, "200x120x60")));
        }

        @Override
        public List<VariantStock> stock(long supplierId, List<String> extVariantIds) {
            return extVariantIds.stream()
                    .map(v -> new VariantStock(
                            v, ITEMS.get(v.substring(0, v.length() - 3)).stock()))
                    .toList();
        }

        @Override
        public List<QuoteOption> quote(long supplierId, String extVariantId, QuoteDestination destination) {
            return List.of(
                    new QuoteOption("EXP", "Express", Money.usd("7.00"), 2, 3),
                    new QuoteOption("STD", "Standard", Money.usd("2.50"), 5, 7));
        }
    }

    // ---------------------------------------------------------------- AI 应答

    static final Pattern SIGNAL_LINE = Pattern.compile("(\\d+)\\|(\\w+)\\|(\\w+)\\|([^|\\\\\"]*)\\|");
    static final Map<String, String> TOPIC_OF = Map.of(
            "neck fan", "neck fan",
            "portable neck fan", "neck fan",
            "insulated tumbler", "insulated tumbler",
            "pet fountain", "pet water fountain",
            "galaxy projector", "galaxy projector");

    /** 聚类：按请求里的信号行分组（未知词各自成题，「weather news」不是商品，跳过）。 */
    static String cluster(String body) {
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        Matcher m = SIGNAL_LINE.matcher(body);
        while (m.find()) {
            String text = m.group(4).strip();
            if (text.equals("weather news")) {
                continue;
            }
            groups.computeIfAbsent(TOPIC_OF.getOrDefault(text, text), k -> new ArrayList<>())
                    .add(Integer.parseInt(m.group(1)));
        }
        StringBuilder sb = new StringBuilder("{\"topics\":[");
        boolean first = true;
        for (Map.Entry<String, List<Integer>> e : groups.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            String name = e.getKey();
            String terms = name.equals("neck fan") ? "\"neck fan\",\"portable neck fan\"" : "\"" + name + "\"";
            sb.append("{\"name\":\"")
                    .append(name)
                    .append("\",\"categoryId\":0,\"searchTerms\":[")
                    .append(terms)
                    .append("],\"sampleDesc\":\"A typical ")
                    .append(name)
                    .append(".\",\"signals\":")
                    .append(e.getValue())
                    .append('}');
        }
        return sb.append("]}").toString();
    }

    static final String ANALYSIS = "{\"outlook\":\"PROMISING\",\"outlookSummary\":\"需求稳定。\","
            + "\"trend\":{\"stage\":\"EMERGING\",\"seasonality\":\"夏季\"},"
            + "\"price\":{\"low\":21.99,\"high\":29.99,\"recommended\":24.99,\"rationale\":\"主流区间。\","
            + "\"competitorPrices\":[{\"price\":24.99,\"url\":\"" + ClaudeApiStub.WEB_SEARCH_URL
            + "\",\"title\":\"Gift guide\"},{\"price\":14.99,\"url\":\"" + UNVERIFIED_URL + "\",\"title\":\"x\"}]},"
            + "\"expectation\":{\"sales30dLow\":10,\"sales30dHigh\":40,\"conversionLow\":0.01,\"conversionHigh\":0.03},"
            + "\"risks\":[{\"type\":\"SEASONAL\",\"description\":\"季节性。\",\"severity\":\"MEDIUM\"}],"
            + "\"recommendation\":{\"action\":\"LIST\",\"reason\":\"利润与时效达标。\"},"
            + "\"citations\":[{\"url\":\"" + ClaudeApiStub.WEB_SEARCH_URL
            + "\",\"excerpt\":\"Neck fans top the list.\"}]}";

    static String respond(String body) {
        if (body.contains("You group raw trend signals")) {
            return cluster(body);
        }
        if (body.contains("You rank supplier catalog items")) {
            return "{\"order\":[]}";
        }
        if (body.contains("You screen product titles")) {
            StringBuilder sb = new StringBuilder("{\"results\":[");
            for (int i = 0; i < 10; i++) {
                sb.append(i == 0 ? "" : ",")
                        .append("{\"index\":")
                        .append(i)
                        .append(",\"risk\":\"NONE\",\"brand\":\"\"}");
            }
            return sb.append("]}").toString();
        }
        if (body.contains("You are a product analyst")) {
            return ANALYSIS;
        }
        return null;
    }

    // ---------------------------------------------------------------- 测试

    @Autowired
    PipelineRunner runner;

    @Autowired
    SelectionQueryApi query;

    @Autowired
    PipelineRepository pipeline;

    @Autowired
    com.yuanyuan.agent.api.AiCompletionApi ai;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    LocalDate today;

    @AfterAll
    void stopStub() {
        STUB.close();
    }

    @BeforeEach
    void reset() {
        for (String f : List.of("selection.enabled", "selection.pipeline", "selection.ai-report", "agent.ai")) {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = ?")
                    .param(f)
                    .update();
        }
        flags.invalidate();
        config("selection.supplier-ids", String.valueOf(SUPPLIER));
        config("selection.cluster.mode", "SYNC");
        STUB.mode(ClaudeApiStub.Mode.OK);
        STUB.responder(SelectionPipelineIntegrationTest::respond);
        wipe();
        jdbc.sql("INSERT IGNORE INTO brand (id, name, status, deleted, created_at, updated_at)"
                        + " VALUES (88001, 'Stanley', 'ENABLED', 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        today = runner.today();
        signal(1, "internal", "SEARCH_QUERY", "neck fan", "COUNT", "40", null);
        signal(2, "websearch", "PRODUCT_MENTION", "portable neck fan", "MENTIONS", "4", null);
        signal(3, "youtube", "VIDEO", "neck fan", "COUNT", "120", null);
        signal(4, "internal", "SEARCH_QUERY", "insulated tumbler", "COUNT", "30", null);
        signal(
                5,
                "internal",
                "PRODUCT_MENTION",
                "pet fountain",
                "COUNT",
                "12",
                "{\"title\":\"Cat Water Fountain\",\"observedPrice\":\"12.00 USD\"}");
        signal(6, "websearch", "KEYWORD", "galaxy projector", "MENTIONS", "2", null);
        signal(7, "websearch", "KEYWORD", "weather news", "MENTIONS", "1", null);
    }

    void wipe() {
        for (String t : List.of(
                "sel_score",
                "sel_pipeline_run",
                "sel_candidate",
                "sel_topic_signal",
                "sel_topic",
                "sel_ai_run",
                "sel_signal")) {
            jdbc.sql("DELETE FROM " + t).update();
        }
    }

    void signal(long id, String source, String kind, String text, String metric, String raw, String productHint) {
        jdbc.sql("""
                        INSERT INTO sel_signal (id, source_code, biz_date, dedup_key, kind, text, category_hint, metric_type, raw_value,
                                                evidence, product_hint, region, observed_at, window_from, window_to, created_by, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, 'US', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3) - INTERVAL 7 DAY,
                                UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3))""")
                .params(
                        9_000_000L + id,
                        source,
                        today,
                        "x2|" + id,
                        kind,
                        text,
                        metric,
                        new java.math.BigDecimal(raw),
                        "[{\"url\":\"https://news.example.com/s" + id + "\",\"title\":\"Source " + id
                                + "\",\"publisher\":\"News\",\"excerpt\":\"\"}]",
                        productHint)
                .update();
    }

    void config(String key, String value) {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        sysConfig.invalidate();
    }

    PipelineRunner.Outcome runToday() {
        PipelineRunner.Outcome o = runner.run(today);
        assertThat(o.status()).as("pipeline outcome").isEqualTo("SUCCEEDED");
        return o;
    }

    String candidateStatus(String extProductId) {
        return jdbc.sql("SELECT status FROM sel_candidate WHERE ext_product_id = ? AND last_biz_date = ?")
                .params(extProductId, today)
                .query(String.class)
                .single();
    }

    String filterResult(String extProductId) {
        return jdbc.sql("SELECT filter_result FROM sel_candidate WHERE ext_product_id = ? AND last_biz_date = ?")
                .params(extProductId, today)
                .query(String.class)
                .single();
    }

    String sourcing(String topic) {
        return jdbc.sql("SELECT sourcing_status FROM sel_topic WHERE name = ?")
                .param(topic)
                .query(String.class)
                .single();
    }

    @Test
    @Order(0)
    void standardTierDefaultsToSonnet() {
        // 总控决定 X2-3：迁移把仍是旧缺省值（Opus）的标准档改为 Sonnet 5.5，并补 Sonnet 单价
        assertThat(jdbc.sql("SELECT config_value FROM sys_config WHERE config_key = 'agent.ai.model.standard'")
                        .query(String.class)
                        .single())
                .isEqualTo("claude-sonnet-5-5");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM sys_config WHERE config_key LIKE 'agent.ai.price.claude-sonnet-5-5.%'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(4);
        assertThat(jdbc.sql(
                                "SELECT enabled FROM feature_flag WHERE flag_key IN ('selection.pipeline', 'selection.ai-report')")
                        .query(Integer.class)
                        .list())
                .as("seeded on by this test's reset; the migration seeds 0")
                .containsOnly(1);
    }

    @Test
    @Order(1)
    void filteredCandidatesNotRecommended() {
        PipelineRunner.Outcome o = runToday();
        assertThat(o.run().orElseThrow().signalCount()).isEqualTo(7);
        assertThat(o.run().orElseThrow().topicCount()).isEqualTo(4);
        assertThat(o.run().orElseThrow().clusterMode()).isEqualTo("SYNC");

        List<RecommendationView> list = query.today();
        assertThat(list)
                .extracting(RecommendationView::extProductId)
                .containsExactlyInAnyOrder("FAN-1", "FAN-2", "FAN-3");
        assertThat(list).extracting(RecommendationView::rank).containsExactly(1, 2, 3);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM sel_candidate WHERE ext_product_id = 'FAN-4'")
                        .query(Integer.class)
                        .single())
                .as("only the top 3 per topic are kept")
                .isZero();

        assertThat(candidateStatus("TUM-1")).isEqualTo("FILTERED");
        assertThat(filterResult("TUM-1")).contains("\"BRAND_IP\"");
        assertThat(candidateStatus("TUM-2")).isEqualTo("FILTERED");
        assertThat(filterResult("TUM-2")).contains("\"STOCK_INSUFFICIENT\"");
        assertThat(candidateStatus("PET-1")).isEqualTo("FILTERED");
        assertThat(filterResult("PET-1")).contains("\"MARGIN_BELOW_FLOOR\"");
        long petId = jdbc.sql("SELECT id FROM sel_candidate WHERE ext_product_id = 'PET-1'")
                .query(Long.class)
                .single();
        SelectionQueryApi.CandidateDetailView pet = query.detail(petId).orElseThrow();
        assertThat(pet.filterHits())
                .extracting(SelectionQueryApi.FilterHitView::messageKey)
                .contains("SELECTION_FILTER.MARGIN_BELOW_FLOOR");
        assertThat(pet.latest()).as("filtered candidates are not scored").isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM sel_score s JOIN sel_candidate c ON c.id = s.candidate_id"
                                + " WHERE c.status <> 'PASSED'")
                        .query(Integer.class)
                        .single())
                .isZero();

        RecommendationView fan1 = list.stream()
                .filter(v -> v.extProductId().equals("FAN-1"))
                .findFirst()
                .orElseThrow();
        // 建议价 19.99：6.00 + 2.50（不超过 8 天的最便宜方式）+ 手续费 0.58 + 0.30 + 退货预留 1.00 + 获客 3.00 = 13.38
        assertThat(fan1.sourceCost()).isEqualTo(Money.usd("6.00"));
        assertThat(fan1.shippingCost()).isEqualTo(Money.usd("2.50"));
        assertThat(fan1.suggestedPrice()).isEqualTo(Money.usd("19.99"));
        assertThat(fan1.landedCost()).isEqualTo(Money.usd("13.38"));
        assertThat(fan1.marginAmount()).isEqualTo(Money.usd("6.61"));
        assertThat(fan1.sourceCount()).as("internal, websearch, youtube").isEqualTo(3);
        assertThat(fan1.confidence()).isEqualByComparingTo("1.00");
        assertThat(fan1.dimensions()).hasSize(6);
        assertThat(fan1.scoreVersion()).startsWith("sv-");
        assertThat(fan1.notes()).contains("NO_BRAND_DECLARE");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM sel_signal WHERE biz_date = ? AND strength IS NULL")
                        .param(today)
                        .query(Integer.class)
                        .single())
                .as("strength filled in by normalisation")
                .isZero();
    }

    @Test
    @Order(2)
    void catalogDownSkipsTopicOnly() {
        runToday();
        assertThat(sourcing("galaxy projector")).isEqualTo("CATALOG_UNAVAILABLE");
        assertThat(sourcing("neck fan")).isEqualTo("MATCHED");
        assertThat(sourcing("insulated tumbler")).isEqualTo("MATCHED");
        assertThat(query.today()).isNotEmpty();
    }

    @Test
    @Order(3)
    void reportVerifiesCitationsAndRecomputesCompetition() {
        runToday();
        List<RecommendationView> list = query.today();
        assertThat(list).allSatisfy(v -> {
            assertThat(v.reportStatus()).isEqualTo("GENERATED");
            assertThat(v.reportStatusKey()).isEqualTo("SELECTION_REPORT_STATUS.GENERATED");
            assertThat(v.outlook()).isEqualTo("PROMISING");
            assertThat(v.aiRecommendation()).isEqualTo("LIST");
            // 只有带引用的 24.99 算数（14.99 的链接没出现在引用里）；建议价都 ≤ 24.99 → 90 分
            assertThat(v.dimensions())
                    .filteredOn(d -> d.code().equals("competition"))
                    .singleElement()
                    .satisfies(d -> {
                        assertThat(d.score()).isEqualByComparingTo("90.00");
                        assertThat(d.basisArgs()).startsWith("1");
                    });
        });
        SelectionQueryApi.CandidateDetailView d =
                query.detail(list.getFirst().candidateId()).orElseThrow();
        assertThat(d.reportJson()).isPresent();
        assertThat(d.verificationJson().orElseThrow())
                .contains(UNVERIFIED_URL)
                .containsPattern("\"verifiedPriceCount\":\\s*1")
                .contains("\"recommended\"");
        // 分析报告用标准档（Sonnet 5.5）与网页搜索
        assertThat(jdbc.sql("SELECT DISTINCT model FROM agt_ai_call WHERE prompt_code = 'selection-analysis'")
                        .query(String.class)
                        .list())
                .containsExactly("claude-sonnet-5-5");
        assertThat(STUB.messageRequests().stream()
                        .filter(r -> r.body().contains("You are a product analyst"))
                        .toList())
                .isNotEmpty()
                .allSatisfy(r -> assertThat(r.body()).contains("\"web_search"));
        // 第二次跑（7 天内）沿用报告，不再调 AI
        long before = jdbc.sql("SELECT COUNT(*) FROM agt_ai_call WHERE prompt_code = 'selection-analysis'")
                .query(Long.class)
                .single();
        runner.rerun(today);
        assertThat(query.today()).allSatisfy(v -> assertThat(v.reportStatus()).isEqualTo("REUSED"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM agt_ai_call WHERE prompt_code = 'selection-analysis'")
                        .query(Long.class)
                        .single())
                .isEqualTo(before);
    }

    record Snapshot(
            String topic,
            String product,
            String variant,
            String landed,
            String price,
            String total,
            int rank,
            String dims) {}

    List<Snapshot> snapshot() {
        return jdbc.sql("""
                        SELECT t.name, c.ext_product_id, c.ext_variant_id, c.landed_cost, c.suggested_price, s.total, s.rank_no,
                               s.dimensions
                          FROM sel_score s JOIN sel_candidate c ON c.id = s.candidate_id JOIN sel_topic t ON t.id = c.topic_id
                         WHERE s.biz_date = ? ORDER BY s.rank_no""")
                .param(today)
                .query((rs, i) -> new Snapshot(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getBigDecimal(4).toPlainString(),
                        rs.getBigDecimal(5).toPlainString(),
                        rs.getBigDecimal(6).toPlainString(),
                        rs.getInt(7),
                        rs.getString(8)))
                .list();
    }

    List<String> filtered() {
        return jdbc.sql("SELECT CONCAT(ext_product_id, ':', status, ':', filter_result) FROM sel_candidate"
                        + " WHERE last_biz_date = ? ORDER BY ext_product_id")
                .param(today)
                .query(String.class)
                .list();
    }

    @Test
    @Order(4)
    void samePipelineInputIsReproducible() {
        runToday();
        List<Snapshot> first = snapshot();
        List<String> firstFiltered = filtered();
        assertThat(first).hasSize(3);
        // 第二次先清空当日结果（含主题、候选与 AI 产出），同一输入重跑
        for (String t : List.of(
                "sel_score", "sel_pipeline_run", "sel_candidate", "sel_topic_signal", "sel_topic", "sel_ai_run")) {
            jdbc.sql("DELETE FROM " + t).update();
        }
        jdbc.sql("UPDATE sel_signal SET strength = NULL").update();
        runToday();
        assertThat(snapshot()).isEqualTo(first);
        assertThat(filtered()).isEqualTo(firstFiltered);
    }

    /** 放在最后：模型服务 500 会让运行时的熔断打开，影响之后的 AI 调用。 */
    @Test
    @Order(9)
    void aiDownListStillProduced() {
        STUB.mode(ClaudeApiStub.Mode.SERVER_ERROR);
        PipelineRunner.Outcome o = runToday();
        assertThat(o.run().orElseThrow().clusterMode()).isEqualTo("RULE");
        List<RecommendationView> list = query.today();
        assertThat(list).isNotEmpty().allSatisfy(v -> {
            assertThat(v.total()).isPositive();
            assertThat(v.suggestedPrice()).isNotNull();
            assertThat(v.landedCost()).isNotNull();
            assertThat(v.reportStatus()).isEqualTo("NOT_GENERATED");
            assertThat(v.reportStatusKey()).isEqualTo("SELECTION_REPORT_STATUS.NOT_GENERATED");
            assertThat(v.outlook()).isNull();
            assertThat(v.notes()).contains("BRAND_SCREEN_UNCHECKED");
        });
        assertThat(list).extracting(RecommendationView::extProductId).contains("FAN-1");
    }

    @Test
    @Order(6)
    void rejectedTopicSuppressed30Days() {
        runToday();
        long topic = jdbc.sql("SELECT id FROM sel_topic WHERE name = 'neck fan'")
                .query(Long.class)
                .single();
        // X3 的驳回会写 SUPPRESSED；本卡直接写
        pipeline.suppressTopic(topic, today.plusDays(30), java.time.LocalDateTime.now(java.time.ZoneOffset.UTC));
        runner.rerun(today);
        assertThat(query.today())
                .extracting(RecommendationView::extProductId)
                .doesNotContain("FAN-1", "FAN-2", "FAN-3");
        assertThat(sourcing("neck fan")).isEqualTo("SUPPRESSED");
        // 到期（suppressed_until ≤ 今天）恢复
        jdbc.sql("UPDATE sel_topic SET suppressed_until = ? WHERE id = ?")
                .params(today, topic)
                .update();
        runner.rerun(today);
        assertThat(query.today()).extracting(RecommendationView::extProductId).contains("FAN-1");
        assertThat(jdbc.sql("SELECT status FROM sel_topic WHERE id = ?")
                        .param(topic)
                        .query(String.class)
                        .single())
                .isEqualTo("ACTIVE");
    }

    @Test
    @Order(7)
    void batchClusteringResumesAfterBatchCompleted() {
        config("selection.cluster.mode", "BATCH");
        try {
            PipelineRunner.Outcome waiting = runner.run(today);
            assertThat(waiting.status()).isEqualTo("WAITING_BATCH");
            long batchId = waiting.run().orElseThrow().batchId();
            // 批次还没结束：轮询任务来过也只是继续等
            runner.resumeWaiting();
            assertThat(pipeline.run(today).orElseThrow().status()).isIn("WAITING_BATCH", "SUCCEEDED");
            // 批次结束时 AiBatchCompleted 的异步监听器（BatchResultListener）与本线程的 resumeWaiting 都可能接着跑流水线：
            // 监听器认领后状态是 RUNNING，要等它跑完，不能只轮询固定次数就断言（负载高时异步线程慢，原先的 3 次循环会撞上 RUNNING）。
            // 还在等批次时推进一轮批量轮询与续跑；跑着时只等。只改等待，断言不变。
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(60))
                    .pollInterval(java.time.Duration.ofMillis(200))
                    .until(() -> {
                        String status = pipeline.run(today).orElseThrow().status();
                        if ("WAITING_BATCH".equals(status)) {
                            jdbc.sql("UPDATE agt_ai_batch SET next_poll_at = UTC_TIMESTAMP(3) - INTERVAL 1 HOUR"
                                            + " WHERE id = ?")
                                    .param(batchId)
                                    .update();
                            com.yuanyuan.agent.application.AgentTestAccess.pollDueBatches(ai);
                            runner.resumeWaiting();
                        }
                        return !"WAITING_BATCH".equals(status) && !"RUNNING".equals(status);
                    });
            PipelineRepository.RunRow done = pipeline.run(today).orElseThrow();
            assertThat(done.status()).isEqualTo("SUCCEEDED");
            assertThat(done.clusterMode()).isEqualTo("BATCH");
            assertThat(done.topicCount()).isEqualTo(4);
            assertThat(query.today())
                    .extracting(RecommendationView::extProductId)
                    .containsExactlyInAnyOrder("FAN-1", "FAN-2", "FAN-3");
        } finally {
            config("selection.cluster.mode", "SYNC");
        }
    }

    @Test
    @Order(8)
    void twoHundredSignalsThirtyTopicsWithinTwoMinutes() {
        jdbc.sql("DELETE FROM sel_signal").update();
        for (int i = 0; i < 200; i++) {
            int t = i % 30;
            signal(
                    100 + i,
                    i % 2 == 0 ? "internal" : "websearch",
                    "KEYWORD",
                    "trend gadget " + t + " v" + (i / 30),
                    i % 2 == 0 ? "COUNT" : "MENTIONS",
                    String.valueOf(1 + i),
                    null);
        }
        // 「trend gadget 7 v3」等不同写法由 AI 归到同一主题
        STUB.responder(body -> {
            if (body.contains("You group raw trend signals")) {
                Map<String, List<Integer>> g = new LinkedHashMap<>();
                Matcher m = SIGNAL_LINE.matcher(body);
                while (m.find()) {
                    String text = m.group(4).strip();
                    g.computeIfAbsent(text.replaceAll(" v\\d+$", ""), k -> new ArrayList<>())
                            .add(Integer.parseInt(m.group(1)));
                }
                StringBuilder sb = new StringBuilder("{\"topics\":[");
                boolean first = true;
                for (Map.Entry<String, List<Integer>> e : g.entrySet()) {
                    sb.append(first ? "" : ",")
                            .append("{\"name\":\"")
                            .append(e.getKey())
                            .append("\",\"categoryId\":0,\"searchTerms\":[\"")
                            .append(e.getKey())
                            .append("\"],\"sampleDesc\":\"\",\"signals\":")
                            .append(e.getValue())
                            .append('}');
                    first = false;
                }
                return sb.append("]}").toString();
            }
            return respond(body);
        });
        Instant start = Instant.now();
        PipelineRunner.Outcome o = runToday();
        Duration took = Duration.between(start, Instant.now());
        assertThat(o.run().orElseThrow().signalCount()).isEqualTo(200);
        assertThat(o.run().orElseThrow().topicCount()).isEqualTo(30);
        assertThat(query.today()).hasSize(30);
        assertThat(took).isLessThan(Duration.ofMinutes(2));
    }

    /** 认领看状态（全局 review，变更 iteration-5 #857）：正在执行的不能被另一个实例接手，中断超时的、失败的可以。 */
    @Test
    @Order(10)
    void runningPipelineCannotBeClaimedByAnotherInstanceUntilStale() {
        LocalDate day = LocalDate.of(2020, 1, 1);
        pipeline.clearDay(day);
        java.time.LocalDateTime t0 = java.time.LocalDateTime.of(2026, 12, 1, 0, 0);
        assertThat(pipeline.insertRun(990_001L, day, t0)).isTrue();
        // 插入的实例认领自己的新行
        assertThat(pipeline.claim(990_001L, 0, false, true, t0.minusMinutes(180), t0))
                .isTrue();
        // 另一个实例读到同一版本：RUNNING 且未超时，不能接手
        assertThat(pipeline.claim(990_001L, 1, false, false, t0.minusMinutes(180), t0.plusMinutes(5)))
                .isFalse();
        // 超过中断时限没写断点，可以接手
        assertThat(pipeline.claim(990_001L, 1, false, false, t0.plusMinutes(1), t0.plusMinutes(200)))
                .isTrue();
        // 失败的运行可以重新认领（次数加一）
        pipeline.fail(990_001L, "MATCH", "MATCH: Boom", t0.plusMinutes(201));
        PipelineRepository.RunRow failed = pipeline.run(day).orElseThrow();
        assertThat(pipeline.claim(failed.id(), failed.version(), true, false, t0.plusMinutes(22), t0.plusMinutes(202)))
                .isTrue();
        assertThat(pipeline.run(day).orElseThrow().attempts()).isEqualTo(2);
        pipeline.clearDay(day);
    }
}
