package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import com.yuanyuan.aftersale.api.AftersaleStatsApi;
import com.yuanyuan.aftersale.api.AftersaleStatsApi.OfferAftersale;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.analytics.api.ProductTrafficApi;
import com.yuanyuan.analytics.api.ProductTrafficApi.OfferChannel;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.testing.MutableClock;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.growth.api.PostDraftApi;
import com.yuanyuan.growth.api.PostDraftApi.CreatePostDraftCommand;
import com.yuanyuan.product.api.CustomerReviewApi;
import com.yuanyuan.product.api.CustomerReviewApi.RatingSummary;
import com.yuanyuan.selection.api.SelectionReviewApi;
import com.yuanyuan.selection.api.SelectionReviewApi.ActCommand;
import com.yuanyuan.selection.api.SelectionReviewApi.AiStatsView;
import com.yuanyuan.selection.api.SelectionReviewApi.ReviewView;
import com.yuanyuan.supply.api.SourceHealthApi;
import com.yuanyuan.supply.api.SourceHealthApi.OfferSourceHealth;
import com.yuanyuan.supply.api.SourceHealthApi.SupplierHistory;
import com.yuanyuan.trade.api.ProductSalesQueryApi;
import com.yuanyuan.trade.api.ProductSalesQueryApi.OfferSales;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 智能选品上架后复盘（平台 SPI 计划 X4 验收，设计变更 platform-spi #660–#679），MySQL + Redis + 进程内 Claude 桩。选品上架的商品直接写进
 * sel_topic / sel_decision / sel_listing（一键上架由 X3 的测试覆盖），商品与 offer 用最小 SQL 夹具（真实的下架、修改建议与帖子草稿）。
 *
 * <ul>
 *   <li>{@code metricsComeFromApis}（主计划验收）：五个只读 api 用 Mockito 替身包住，卡片指标与替身返回一致；selection 的源码不出现
 *       trade_ / aftersale_ / supply_ / ana_ 等别的模块的表名；
 *   <li>{@code readOnlyApisAggregateTheirOwnTables}：trade、aftersale、supply、analytics 新增的只读 api 按各自的表汇总（真实 SQL）；
 *   <li>{@code boostCreatesPostDraft}（主计划验收）：AI 建议 BOOST → 运营采纳 → growth 有一条 DRAFT 帖子（source SELECTION_REVIEW、
 *       trend_topic_id 与商品的主题一致）；重复采纳与同一 requestId 只一条；
 *   <li>{@code delistAdoptedGoesThroughGateway}：退货率超阈值、AI 建议 DELIST → 采纳 → 进「待我处理」（listing.delist，L1，offer 仍在售、卡片未处理）
 *       → 另一人批准 → offer 下架、发 OfferChanged(OFF_SHELF)、不再生成卡片（AGW，用户 2026-11-20/21 批准改此断言）；
 *   <li>{@code adjustSubmitsEditSuggestion}：AI 建议 ADJUST → 采纳 → 进「待我处理」（listing.retitle，修改建议 0 条）→ 批准 → 商品修改建议（走商品审核），回滚句柄为旧标题
 *       （AGW，用户 2026-11-21 批准改此断言）；
 *   <li>{@code guardDowngradesAndDecline}：没有下架条件的 DELIST 降为 WATCH；不采纳只记录；AI 不可用只出指标卡片；
 *   <li>{@code hitRateComputedAfter30Days}：推进时钟 30 天 → outcome_label 回填、sel_ai_stats 有当月数据、来源可信度；
 *   <li>{@code disabledFlagBlocks}：开关关闭不生成、不能采纳。
 * </ul>
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.buyer.base-url=https://www.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SelectionReviewIntegrationTest {

    static final ClaudeApiStub STUB = new ClaudeApiStub();
    static final long OPERATOR = 21L;
    static final long CATEGORY = 66_001L;
    static final long SUPPLIER = 77_001L;

    /** AI 复盘的回答：按提示里的商品标题关键词决定建议。 */
    static final Pattern TITLE = Pattern.compile("Current title: ([^\\\\\"]*)");

    static String respond(String body) {
        if (!body.contains("You review a product that a US online store listed")) {
            return null;
        }
        Matcher m = TITLE.matcher(body);
        String title = m.find() ? m.group(1) : "";
        if (title.contains("AIDOWN")) {
            return "not json";
        }
        String rec = Stream.of("BOOST", "DELIST", "ADJUST", "KEEP", "WATCH")
                .filter(title::contains)
                .findFirst()
                .orElse("KEEP");
        String newTitle = "ADJUST".equals(rec) ? "Cordless Desk Lamp with 3 Light Modes" : "";
        return "{\"recommendation\":\"" + rec + "\",\"reasons\":[\"销量与预期对比后的判断。\"]," + "\"adjustments\":{\"title\":\""
                + newTitle + "\",\"imageHint\":\"\",\"priceHint\":\"\"}}";
    }

    @DynamicPropertySource
    static void external(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", STUB::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:X4_TEST_ANTHROPIC_KEY");
        r.add("X4_TEST_ANTHROPIC_KEY", () -> "sk-ant-x4-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
    }

    /** 记录 OfferChanged（事务结束后）。 */
    static final List<OfferChanged> OFFER_EVENTS = new CopyOnWriteArrayList<>();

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
        MutableClock mutableClock() {
            return new MutableClock(Instant.now());
        }

        @Bean
        OfferEventRecorder offerEventRecorder() {
            return new OfferEventRecorder();
        }
    }

    static class OfferEventRecorder {
        @RecordedAfterCommit
        public void on(OfferChanged e) {
            OFFER_EVENTS.add(e);
        }
    }

    @MockitoSpyBean
    ProductSalesQueryApi sales;

    @MockitoSpyBean
    AftersaleStatsApi aftersale;

    @MockitoSpyBean
    SourceHealthApi health;

    @MockitoSpyBean
    ProductTrafficApi traffic;

    @MockitoSpyBean
    CustomerReviewApi ratings;

    @Autowired
    SelectionReviewApi reviews;

    @Autowired
    InboxApi inbox;

    @Autowired
    PostDraftApi posts;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    MutableClock clock;

    @BeforeAll
    void setUp() {
        for (String f : List.of(
                "selection.enabled",
                "selection.review",
                "agent.ai",
                "growth.enabled",
                "analytics.attribution",
                "agent.gateway")) {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = ?")
                    .param(f)
                    .update();
        }
        flags.invalidate();
        STUB.mode(ClaudeApiStub.Mode.OK);
        STUB.responder(SelectionReviewIntegrationTest::respond);
        LocalDateTime now = now();
        jdbc.sql(
                        "INSERT INTO category (id, parent_id, level, path, name, is_leaf, sort, status, deleted, version, created_at,"
                                + " updated_at) VALUES (?, 0, 1, ?, 'Lamps', 1, 0, 'ACTIVE', 0, 0, ?, ?)")
                .params(CATEGORY, "/" + CATEGORY + "/", now, now)
                .update();
    }

    @AfterAll
    void tearDown() {
        STUB.close();
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** 一个选品上架的商品：类目、款、产品、在售 offer、主题、决定（含预期）与 LISTED 的上架实例。 */
    record Listed(
            long listingId,
            long decisionId,
            long topicId,
            long productId,
            long offerId,
            long familyId,
            LocalDate listedAtDate) {}

    Listed listed(long n, String title, int listedDaysAgo, String expectationJson, String aiRec) {
        long family = 610_000L + n;
        long product = 620_000L + n;
        long offer = 630_000L + n;
        long topic = 640_000L + n;
        long decision = 650_000L + n;
        long listing = 660_000L + n;
        LocalDateTime now = now();
        LocalDateTime listedAt = now.minusDays(listedDaysAgo).minusHours(1);
        jdbc.sql(
                        "INSERT INTO product_family (id, category_id, name, slug, variant_attr_ids, status, version, created_at,"
                                + " updated_at) VALUES (?, ?, ?, ?, '[]', 'ACTIVE', 0, ?, ?)")
                .params(family, CATEGORY, title, "x4-" + n, now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO product (id, family_id, category_id, product_type, title, variant_key, slug, status, data_source,"
                                + " main_image, version, created_at, updated_at)"
                                + " VALUES (?, ?, ?, 'GOODS', ?, '', ?, 'ACTIVE', 'PLATFORM', ?, 0, ?, ?)")
                .params(
                        product,
                        family,
                        CATEGORY,
                        title,
                        "x4-p-" + n,
                        "https://img.example.test/" + n + "-1.png",
                        now,
                        now)
                .update();
        jdbc.sql(
                        "INSERT INTO offer (id, seller_id, shop_id, product_id, family_id, seller_sku, item_condition, sale_mode,"
                                + " fulfillment_type, return_policy, status, content_review_status, created_via, version, created_at, updated_at)"
                                + " VALUES (?, 1, 1, ?, ?, ?, 'NEW', 'IN_STOCK', 'PHYSICAL',"
                                + " '{\"returnable\":true,\"returnDays\":30,\"buyerPaysReturnShipping\":false,\"policyVersion\":\"v1\"}',"
                                + " 'ON_SHELF', 'APPROVED', 'AGENT', 0, ?, ?)")
                .params(offer, product, family, "SEL-" + decision, now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO sel_topic (id, name, display_name, search_terms, sample_desc, first_seen, last_seen, status, version,"
                                + " created_at, updated_at) VALUES (?, ?, ?, '[]', '', ?, ?, 'ACTIVE', 0, ?, ?)")
                .params(
                        topic,
                        "x4 topic " + n,
                        "X4 topic " + n,
                        listedAt.toLocalDate(),
                        listedAt.toLocalDate(),
                        now,
                        now)
                .update();
        jdbc.sql(
                        "INSERT INTO sel_decision (id, candidate_id, topic_id, biz_date, decision, ai_recommendation, expectation, decided_by,"
                                + " decided_at) VALUES (?, ?, ?, ?, 'LIST', ?, ?, ?, ?)")
                .params(
                        decision,
                        680_000L + n,
                        topic,
                        listedAt.toLocalDate(),
                        aiRec,
                        expectationJson,
                        OPERATOR,
                        listedAt)
                .update();
        jdbc.sql(
                        "INSERT INTO sel_listing (id, decision_id, candidate_id, supplier_id, ext_product_id, ext_variant_id, content, price,"
                                + " stock_cap, status, current_step, product_id, offer_id, listed_at, created_by, version, created_at, updated_at)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, 19.99, 20, 'LISTED', 'DONE', ?, ?, ?, ?, 0, ?, ?)")
                .params(
                        listing,
                        decision,
                        680_000L + n,
                        SUPPLIER,
                        "EXT-" + n,
                        "EXT-" + n + "-V",
                        "{\"title\":\"" + title + "\",\"categoryId\":\"" + CATEGORY
                                + "\",\"imageUrls\":[\"https://img.example.test/" + n + "-1.png\"]}",
                        product,
                        offer,
                        listedAt,
                        OPERATOR,
                        listedAt,
                        listedAt)
                .update();
        return new Listed(listing, decision, topic, product, offer, family, listedAt.toLocalDate());
    }

    static final String EXPECT =
            "{\"sales30dLow\":10,\"sales30dHigh\":30,\"conversionLow\":0.01,\"conversionHigh\":0.03}";

    static OfferSales sold(long orders, long units) {
        return new OfferSales(orders, units, Money.usd("199.90"), Money.usd("10.00"), Money.usd("0.00"), 0);
    }

    void stubSales(long offer, OfferSales s) {
        doReturn(Map.of(offer, s))
                .when(sales)
                .salesByOffer(argThat(ids -> ids != null && ids.contains(offer)), any(), any());
    }

    void stubAftersale(long offer, OfferAftersale a) {
        doReturn(Map.of(offer, a))
                .when(aftersale)
                .byOffer(argThat(ids -> ids != null && ids.contains(offer)), any(), any());
    }

    ReviewView cardOf(Listed l) {
        return reviews.reviews(SelectionReviewApi.ALL, 200).stream()
                .filter(r -> r.listingId() == l.listingId())
                .findFirst()
                .orElseThrow();
    }

    /** MySQL 的 JSON 列读回带空格，比对前按 Jackson 紧凑格式重写。 */
    static String compact(String json) {
        return tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .readTree(json)
                .toString();
    }

    long count(String sql, Object... args) {
        return jdbc.sql(sql).params(args).query(Long.class).single();
    }

    // ---------------------------------------------------------------- 指标只经 api

    @Test
    @Order(1)
    void metricsComeFromApis() throws IOException {
        Listed l = listed(1, "X4 KEEP Lamp", 8, EXPECT, "LIST");
        stubSales(l.offerId(), new OfferSales(7, 9, Money.usd("179.91"), Money.usd("12.00"), Money.usd("19.99"), 1));
        stubAftersale(l.offerId(), new OfferAftersale(2, 1, 1, 0, Money.usd("19.99")));
        doReturn(Map.of(
                        l.offerId(),
                        new OfferSourceHealth(34, true, 7, 1, 1, Money.usd("63.00"), 9, new BigDecimal("0.0500"))))
                .when(health)
                .byOffer(argThat(ids -> ids != null && ids.contains(l.offerId())), any(), any());
        doReturn(List.of(new OfferChannel(
                        l.offerId(),
                        "pinterest",
                        "social",
                        "spring",
                        "pv_abc",
                        new BigDecimal("3"),
                        Money.usd("59.97"))))
                .when(traffic)
                .channelsByOffers(argThat(ids -> ids != null && ids.contains(l.offerId())), any(), any());
        doReturn(Map.of(l.familyId(), 42L))
                .when(traffic)
                .shortLinkClicksForFamilies(argThat(ids -> ids != null && ids.contains(l.familyId())), any(), any());
        doReturn(Map.of(
                        l.familyId(),
                        new RatingSummary(
                                l.familyId(), new BigDecimal("4.5"), 6, Map.of(1, 0, 2, 0, 3, 1, 4, 1, 5, 4), 0)))
                .when(ratings)
                .summaries(argThat(ids -> ids != null && ids.contains(l.familyId())));

        assertThat(reviews.generateDue()).isGreaterThanOrEqualTo(1);
        ReviewView card = cardOf(l);
        assertThat(card.period()).isEqualTo("D7");
        String m = compact(card.metricsJson());
        // 销量与售后、货源、渠道、点击、评分逐项等于替身返回
        assertThat(m)
                .contains(
                        "\"orders\":7",
                        "\"units\":9",
                        "\"revenue\":\"179.91\"",
                        "\"discount\":\"12.00\"",
                        "\"chargebacks\":1")
                .contains("\"returns\":1", "\"notReceived\":1", "\"refunded\":\"19.99\"")
                .contains(
                        "\"available\":34",
                        "\"stockouts\":1",
                        "\"claims\":1",
                        "\"purchasePaid\":\"63.00\"",
                        "\"costChangeRatio\":\"0.0500\"")
                .contains("\"source\":\"pinterest\"", "\"content\":\"pv_abc\"", "\"postVariant\":true")
                .contains("\"clicks\":42", "\"average\":\"4.5\"", "\"count\":6")
                .contains("\"funnelAvailable\":false");
        // 实际毛利 = 179.91 − 12.00 − 63.00
        assertThat(m).contains("\"amount\":\"104.91\"");
        // 7 天的预期下沿 = 10 × 7 / 30 = 2.33：9 件高于上沿 7.00 → ABOVE
        assertThat(card.verdict()).isEqualTo("ABOVE");
        assertThat(card.aiStatus()).isEqualTo("OK");
        assertThat(card.aiRecommendation()).isEqualTo("KEEP");
        verify(sales, atLeastOnce()).salesByOffer(argThat(ids -> ids.contains(l.offerId())), any(), any());
        verify(aftersale, atLeastOnce()).byOffer(argThat(ids -> ids.contains(l.offerId())), any(), any());
        verify(health, atLeastOnce()).byOffer(argThat(ids -> ids.contains(l.offerId())), any(), any());
        verify(traffic, atLeastOnce()).channelsByOffers(argThat(ids -> ids.contains(l.offerId())), any(), any());
        verify(ratings, atLeastOnce()).summaries(anyCollection());
        // 同一周期不重复生成
        reviews.generateDue();
        assertThat(count("SELECT COUNT(*) FROM sel_review WHERE listing_id = ?", l.listingId()))
                .isEqualTo(1);

        // selection 的源码不出现别的模块的表名（复盘指标只经 api；ArchitectureRules 的模块边界规则管包依赖）
        List<String> hits = new ArrayList<>();
        Pattern foreign =
                Pattern.compile("\\b(trade_order|order_item|aftersale_[a-z_]+|supply_[a-z_]+|ana_[a-z_]+)\\b");
        Path root = Paths.get("..", "modules", "selection", "src", "main", "java");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(f)) {
                    String code = line.strip();
                    if (code.startsWith("*") || code.startsWith("/*") || code.startsWith("//")) {
                        continue;
                    }
                    Matcher fm = foreign.matcher(code);
                    if (fm.find() && code.contains("\"")) {
                        hits.add(root.relativize(f) + ": " + fm.group());
                    }
                }
            }
        }
        assertThat(hits).as("selection 不得出现其他模块表名的 SQL 字面量").isEmpty();
        reset(sales, aftersale, health, traffic, ratings);
    }

    // ---------------------------------------------------------------- 只读 api 的真实 SQL

    @Test
    @Order(2)
    void readOnlyApisAggregateTheirOwnTables() {
        long offer = 900_001L;
        LocalDateTime now = now();
        LocalDateTime paid = now.minusDays(2);
        for (int i = 1; i <= 3; i++) {
            String no = "X4O" + i;
            jdbc.sql(
                            "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type, split_key,"
                                    + " status, flow_code, order_flow_type, flow_version, stage, stage_entered_at, item_amount, pay_amount, paid_at,"
                                    + " created_at, updated_at) VALUES (?, ?, ?, 9, 1, 1, 'PHYSICAL', 'k', 'WAIT_SHIP', 'f', 'NORMAL', 1, 'S', ?,"
                                    + " 20.00, 21.50, ?, ?, ?)")
                    .params(910_000L + i, no, "X4P" + i, paid, i == 3 ? null : paid, paid, paid)
                    .update();
            jdbc.sql(
                            "INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, title, product_snapshot, offer_snapshot,"
                                    + " unit_price, regular_price, price_source, price_version, quantity, item_amount, discount_amount, pay_amount,"
                                    + " refunded_amount, after_sale_policy, created_at, updated_at)"
                                    + " VALUES (?, ?, 1, 1, ?, 'Lamp', '{}', '{}', 10.00, 10.00, 'REGULAR', 1, 2, 20.00, 1.50, 18.50, ?, '{}', ?, ?)")
                    .params(920_000L + i, no, offer, i == 1 ? new BigDecimal("18.50") : BigDecimal.ZERO, paid, paid)
                    .update();
        }
        jdbc.sql(
                        "INSERT INTO trade_order_dispute (order_no, dispute_no, parent_order_no, status, created_at, updated_at)"
                                + " VALUES ('X4O2', 'DP1', 'X4P2', 'OPEN', ?, ?)")
                .params(paid, paid)
                .update();
        Instant from = clock.instant().minus(Duration.ofDays(7));
        Instant to = clock.instant();
        OfferSales s = sales.salesByOffer(List.of(offer), from, to).get(offer);
        // 第 3 单没支付不计
        assertThat(s.orders()).isEqualTo(2);
        assertThat(s.units()).isEqualTo(4);
        assertThat(s.revenue().amount()).isEqualByComparingTo("40.00");
        assertThat(s.discount().amount()).isEqualByComparingTo("3.00");
        assertThat(s.refunded().amount()).isEqualByComparingTo("18.50");
        assertThat(s.chargebacks()).isEqualTo(1);
        assertThatThrownBy(() -> sales.salesByOffer(List.of(offer), to, from)).isInstanceOf(BizException.class);
        assertThat(sales.salesByOffer(List.of(), from, to)).isEmpty();

        // 售后：一单退货退款（退款成功）、一单未收到货转了客服、一单被驳回不计
        String[][] as = {
            {"AS1", "RETURN_REFUND", "NOT_AS_DESCRIBED", "REFUNDED", "SUCCEEDED", null},
            {"AS2", "REFUND_ONLY_SHIPPED", "NOT_RECEIVED", "WAIT_SELLER_AUDIT", null, "CS1"},
            {"AS3", "RETURN_REFUND", "NOT_AS_DESCRIBED", "REJECTED", null, null}
        };
        int k = 0;
        for (String[] a : as) {
            k++;
            jdbc.sql(
                            "INSERT INTO aftersale_order (id, aftersale_no, order_no, parent_order_no, pay_no, user_id, seller_id, initiator, type,"
                                    + " reason_code, responsibility, apply_amount, status, refund_status, case_no, created_at, updated_at)"
                                    + " VALUES (?, ?, 'X4O1', 'X4P1', 'PAY1', 9, 1, 'BUYER', ?, ?, 'SELLER', 10.00, ?, ?, ?, ?, ?)")
                    .params(930_000L + k, a[0], a[1], a[2], a[3], a[4], a[5], paid, paid)
                    .update();
            jdbc.sql(
                            "INSERT INTO aftersale_item (id, aftersale_no, item_id, offer_id, title, quantity, line_quantity, line_pay_amount,"
                                    + " line_refunded_before, max_refundable, apply_amount, approved_amount, created_at, updated_at)"
                                    + " VALUES (?, ?, 920001, ?, 'Lamp', 1, 2, 18.50, 0, 9.25, 9.25, 9.25, ?, ?)")
                    .params(940_000L + k, a[0], offer, paid, paid)
                    .update();
        }
        OfferAftersale a = aftersale.byOffer(List.of(offer), from, to).get(offer);
        assertThat(a.aftersales()).isEqualTo(2);
        assertThat(a.returns()).isEqualTo(1);
        assertThat(a.notReceived()).isEqualTo(1);
        assertThat(a.disputes()).isEqualTo(1);
        assertThat(a.refunded().amount()).isEqualByComparingTo("9.25");

        // 货源：绑定、库存 0（缺货）、一张已受理（实付含运费）、一张缺货拒单、一笔索赔、一次成本上涨
        jdbc.sql(
                        "INSERT INTO supply_sku_binding (id, supplier_id, offer_id, product_id, source_variant_id, pack_qty, priority, warehouse_id,"
                                + " active, created_at, updated_at) VALUES (950001, ?, ?, 1, 960001, 1, 10, 1, 1, ?, ?)")
                .params(SUPPLIER, offer, now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO supply_source_stock (id, supplier_id, source_variant_id, warehouse_code, available, observed_at, updated_at)"
                                + " VALUES (950101, ?, 960001, 'US1', 0, ?, ?)")
                .params(SUPPLIER, now, now)
                .update();
        Object[][] pos = {
            {970001L, "PO1", "DELIVERED", null, new BigDecimal("14.00")},
            {970002L, "PO2", "REJECTED", "OUT_OF_STOCK", null}
        };
        for (Object[] po : pos) {
            jdbc.sql(
                            "INSERT INTO supply_purchase_order (id, po_no, root_po_no, delivery_no, route_seq, fulfillment_no, order_no, seller_id,"
                                    + " supplier_id, provider_code, connection_id, biz_code, warehouse_id, mode, ship_to_enc, address_version, status,"
                                    + " expected_total, max_acceptable_total, actual_total, currency, reject_code, submitted_at, version, created_at,"
                                    + " updated_at) VALUES (?, ?, ?, ?, 1, 'F1', 'X4O1', 1, ?, 'manual', 'manual-main', 'self.vsmall.2c', 1,"
                                    + " 'DROPSHIP_TO_CONSUMER', X'00', 1, ?, 12.00, 13.00, ?, 'USD', ?, ?, 0, ?, ?)")
                    .params(po[0], po[1], po[1], "D-" + po[1], SUPPLIER, po[2], po[4], po[3], paid, paid, paid)
                    .update();
            jdbc.sql(
                            "INSERT INTO supply_purchase_order_line (id, supplier_id, po_id, line_no, item_id, offer_id, binding_id, source_variant_id,"
                                    + " ext_variant_id, order_qty, qty, expected_unit_cost, actual_unit_cost, currency, created_at)"
                                    + " VALUES (?, ?, ?, '1', 920001, ?, 950001, 960001, 'EXT-V', 2, 2, 6.00, 6.00, 'USD', ?)")
                    .params(((Long) po[0]) + 100, SUPPLIER, po[0], offer, paid)
                    .update();
        }
        jdbc.sql(
                        "INSERT INTO supply_claim (id, claim_no, supplier_id, po_id, type, reason_code, status, currency, created_at, updated_at)"
                                + " VALUES (980001, 'AS1', ?, 970001, 'REFUND', 'DAMAGED', 'DRAFT', 'USD', ?, ?)")
                .params(SUPPLIER, paid, paid)
                .update();
        jdbc.sql(
                        "INSERT INTO supply_cost_history (id, supplier_id, source_variant_id, old_amount, new_amount, currency, source, observed_at,"
                                + " created_at) VALUES (990001, ?, 960001, 6.00, 6.60, 'USD', 'PULL', ?, ?)")
                .params(SUPPLIER, paid, paid)
                .update();
        OfferSourceHealth h = health.byOffer(List.of(offer), from, to).get(offer);
        assertThat(h.available()).isZero();
        assertThat(h.stockKnown()).isTrue();
        assertThat(h.purchaseOrders()).isEqualTo(1);
        assertThat(h.stockouts()).isEqualTo(1);
        assertThat(h.claims()).isEqualTo(1);
        // 行成本 12.00 + 实付高出部分 2.00（运费）
        assertThat(h.purchasePaid().amount()).isEqualByComparingTo("14.00");
        assertThat(h.purchaseUnits()).isEqualTo(2);
        assertThat(h.costChangeRatio()).isEqualByComparingTo("0.1000");
        SupplierHistory sh = health.bySupplier(List.of(SUPPLIER, 1L), from, to).get(SUPPLIER);
        assertThat(sh.purchaseOrders()).isEqualTo(2);
        assertThat(sh.stockouts()).isEqualTo(1);
        assertThat(sh.claims()).isEqualTo(1);
        assertThat(health.bySupplier(List.of(1L), from, to).get(1L).purchaseOrders())
                .isZero();

        // 分析：归因订单按来源拆分（X4O2 没有归因行记 direct），详情页短链点击按款
        jdbc.sql(
                        "INSERT INTO ana_order_offer (order_no, item_id, offer_id, product_id, title, quantity, paid_at, created_at)"
                                + " VALUES ('X4O1', 920001, ?, 1, 'Lamp', 2, ?, ?), ('X4O2', 920002, ?, 1, 'Lamp', 2, ?, ?)")
                .params(offer, paid, paid, offer, paid, paid)
                .update();
        jdbc.sql(
                        "INSERT INTO ana_order_attribution (id, order_no, model, source, medium, campaign, content, weight, revenue, currency,"
                                + " paid_at, created_at) VALUES (990101, 'X4O1', 'LAST_NON_DIRECT', 'pinterest', 'social', 'spring', 'pv_x', 1, 18.50,"
                                + " 'USD', ?, ?)")
                .params(paid, paid)
                .update();
        List<OfferChannel> ch = traffic.channelsByOffers(List.of(offer), from, to);
        assertThat(ch).extracting(OfferChannel::source).containsExactlyInAnyOrder("pinterest", "direct");
        assertThat(ch.stream()
                        .filter(c -> c.source().equals("pinterest"))
                        .findFirst()
                        .orElseThrow()
                        .content())
                .isEqualTo("pv_x");
        jdbc.sql("INSERT INTO ana_short_link (id, code, target_url, status, created_by, created_at, updated_at)"
                        + " VALUES (990201, 'x4abcd', 'https://www.example.test/p/lamp-610009', 'ACTIVE', 1, ?, ?)")
                .params(paid, paid)
                .update();
        jdbc.sql("INSERT INTO ana_link_click_hourly (short_link_id, hour, device_class, clicks, bot_clicks, updated_at)"
                        + " VALUES (990201, ?, 'MOBILE', 5, 1, ?)")
                .params(paid.withMinute(0).withSecond(0).withNano(0), paid)
                .update();
        assertThat(traffic.shortLinkClicksForFamilies(List.of(610_009L, 1L), from, to))
                .containsEntry(610_009L, 5L);
    }

    // ---------------------------------------------------------------- 加推

    @Test
    @Order(3)
    void boostCreatesPostDraft() {
        Listed l = listed(3, "X4 BOOST Lamp", 8, EXPECT, "LIST");
        stubSales(l.offerId(), sold(12, 20));
        reviews.generateDue();
        ReviewView card = cardOf(l);
        assertThat(card.aiRecommendation()).isEqualTo("BOOST");
        assertThat(card.verdict()).isEqualTo("ABOVE");

        ReviewView acted;
        try {
            acted = reviews.act(new ActCommand(card.reviewId(), true, null, null, null, OPERATOR));
        } catch (BizException e) {
            throw new AssertionError("boost failed: " + e.details(), e);
        }
        assertThat(acted.humanAction()).isEqualTo("ADOPTED");
        assertThat(acted.actionStatus()).isEqualTo("DONE");
        assertThat(count("SELECT COUNT(*) FROM grw_post WHERE request_id = ?", "review:" + card.reviewId()))
                .isEqualTo(1);
        Map<String, Object> post = jdbc.sql("SELECT status, source, trend_topic_id FROM grw_post WHERE request_id = ?")
                .param("review:" + card.reviewId())
                .query()
                .singleRow();
        assertThat(post.get("status")).isEqualTo("DRAFT");
        assertThat(post.get("source")).isEqualTo(PostDraftApi.SOURCE_SELECTION_REVIEW);
        assertThat(((Number) post.get("trend_topic_id")).longValue()).isEqualTo(l.topicId());
        assertThat(acted.actionResultJson()).contains("postId");

        // 重复采纳被拒；同一 requestId 再生成也只有一条
        assertThatThrownBy(() -> reviews.act(new ActCommand(card.reviewId(), true, null, null, null, OPERATOR)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("SEL_REVIEW_ALREADY_ACTED");
        posts.createDraft(new CreatePostDraftCommand(
                "review:" + card.reviewId(),
                "again",
                null,
                l.topicId(),
                null,
                List.of(l.productId()),
                List.of(new PostDraftApi.VariantTarget(com.yuanyuan.growth.api.Platform.PINTEREST, null)),
                false,
                PostDraftApi.SOURCE_SELECTION_REVIEW,
                OPERATOR));
        assertThat(count("SELECT COUNT(*) FROM grw_post WHERE request_id = ?", "review:" + card.reviewId()))
                .isEqualTo(1);
        reset(sales);
    }

    // ---------------------------------------------------------------- 建议下架

    @Test
    @Order(4)
    void delistAdoptedGoesThroughGateway() {
        Listed l = listed(4, "X4 DELIST Lamp", 8, EXPECT, "LIST");
        stubSales(l.offerId(), sold(10, 10));
        stubAftersale(l.offerId(), new OfferAftersale(4, 4, 0, 0, Money.usd("79.96")));
        reviews.generateDue();
        ReviewView card = cardOf(l);
        assertThat(card.aiRecommendation()).isEqualTo("DELIST");
        assertThat(card.delistConditions()).containsExactly("RETURN_RATE");

        OFFER_EVENTS.clear();
        // 采纳 = 经动作网关提交 listing.delist（L1）：进「待我处理」，还没下架
        ReviewView submitted = reviews.act(new ActCommand(card.reviewId(), true, "退货太多", null, null, OPERATOR));
        assertThat(submitted.humanAction()).isNull();
        assertThat(submitted.pendingInboxItemId()).isNotNull();
        InboxApi.InboxItemView item = inbox.get(submitted.pendingInboxItemId());
        assertThat(item.actionCode()).isEqualTo("listing.delist");
        assertThat(item.status()).isEqualTo("PENDING");
        assertThat(item.level().name()).isEqualTo("L1");
        assertThat(jdbc.sql("SELECT status FROM offer WHERE id = ?")
                        .param(l.offerId())
                        .query(String.class)
                        .single())
                .isEqualTo("ON_SHELF");
        // 重复点采纳不会再提交一条
        assertThat(reviews.act(new ActCommand(card.reviewId(), true, "退货太多", null, null, OPERATOR))
                        .pendingInboxItemId())
                .isEqualTo(item.id());

        // 批准后下架
        inbox.approve(item.id(), OPERATOR + 1);
        ReviewView acted = reviews.review(card.reviewId());
        assertThat(acted.humanAction()).isEqualTo("ADOPTED");
        assertThat(acted.pendingInboxItemId()).isNull();
        assertThat(compact(acted.actionResultJson())).contains("\"rollback\":\"onShelf\"");
        assertThat(jdbc.sql("SELECT status FROM offer WHERE id = ?")
                        .param(l.offerId())
                        .query(String.class)
                        .single())
                .isEqualTo("OFF_SHELF");
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(10))
                .until(() -> OFFER_EVENTS.stream()
                        .anyMatch(e -> e.offerId() == l.offerId() && e.changeType() == OfferChangeType.OFF_SHELF));
        assertThat(jdbc.sql("SELECT status FROM sel_listing WHERE id = ?")
                        .param(l.listingId())
                        .query(String.class)
                        .single())
                .isEqualTo("DELISTED");
        // 下架后不再生成卡片
        clock.advance(Duration.ofDays(7));
        try {
            reviews.generateDue();
            assertThat(count("SELECT COUNT(*) FROM sel_review WHERE listing_id = ?", l.listingId()))
                    .isEqualTo(1);
        } finally {
            clock.advance(Duration.ofDays(-7));
        }
        reset(sales, aftersale);
    }

    // ---------------------------------------------------------------- 调整

    @Test
    @Order(5)
    void adjustSubmitsEditSuggestion() {
        Listed l = listed(5, "X4 ADJUST Lamp", 8, EXPECT, "LIST");
        stubSales(l.offerId(), sold(3, 3));
        reviews.generateDue();
        ReviewView card = reviews.review(cardOf(l).reviewId());
        assertThat(card.aiRecommendation()).isEqualTo("ADJUST");
        assertThat(card.adjustments().title()).isEqualTo("Cordless Desk Lamp with 3 Light Modes");
        assertThat(card.imageOptions()).contains("https://img.example.test/5-1.png");

        // 主图不在商品图片里：不合法
        assertThatThrownBy(() -> reviews.act(new ActCommand(
                        card.reviewId(), true, null, null, "https://elsewhere.example.test/x.png", OPERATOR)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("SEL_REVIEW_ADJUST_INVALID");
        // 采纳 = 经动作网关提交 listing.retitle（L1，用户 2026-11-21 批准改此断言）：进「待我处理」，还没有修改建议
        ReviewView submitted = reviews.act(new ActCommand(card.reviewId(), true, null, null, null, OPERATOR));
        assertThat(submitted.humanAction()).isNull();
        assertThat(submitted.pendingInboxItemId()).isNotNull();
        assertThat(inbox.get(submitted.pendingInboxItemId()).actionCode()).isEqualTo("listing.retitle");
        assertThat(count(
                        "SELECT COUNT(*) FROM product_submission WHERE submission_type = 'EDIT_SUGGESTION' AND target_product_id = ?",
                        l.productId()))
                .isZero();
        inbox.approve(submitted.pendingInboxItemId(), OPERATOR + 1);
        ReviewView acted = reviews.review(card.reviewId());
        assertThat(acted.actionStatus()).isEqualTo("DONE");
        assertThat(compact(acted.actionResultJson()))
                .contains("\"title\":\"X4 ADJUST Lamp\"")
                .contains("submissionId");
        assertThat(count(
                        "SELECT COUNT(*) FROM product_submission WHERE submission_type = 'EDIT_SUGGESTION' AND target_product_id = ?",
                        l.productId()))
                .isEqualTo(1);
        reset(sales);
    }

    // ---------------------------------------------------------------- 护栏、不采纳、AI 不可用

    @Test
    @Order(6)
    void guardDowngradesAndDecline() {
        Listed weak = listed(6, "X4 DELIST Weak Lamp", 8, EXPECT, "LIST");
        stubSales(weak.offerId(), sold(2, 2));
        Listed down = listed(7, "X4 AIDOWN Lamp", 8, null, "WATCH");
        stubSales(down.offerId(), sold(1, 1));
        reviews.generateDue();
        ReviewView w = cardOf(weak);
        assertThat(w.aiRaw()).isEqualTo("DELIST");
        assertThat(w.aiRecommendation()).isEqualTo("WATCH");
        assertThat(w.guardCode()).isEqualTo("DELIST_CONDITION_UNMET");
        ReviewView declined = reviews.act(new ActCommand(w.reviewId(), false, "再看一周", null, null, OPERATOR));
        assertThat(declined.humanAction()).isEqualTo("DECLINED");
        assertThat(declined.actionNote()).isEqualTo("再看一周");
        assertThat(reviews.reviews(SelectionReviewApi.ACTED, 50))
                .extracting(ReviewView::reviewId)
                .contains(w.reviewId());

        ReviewView d = cardOf(down);
        assertThat(d.aiStatus()).isEqualTo("NOT_GENERATED");
        assertThat(d.aiRecommendation()).isNull();
        assertThat(d.verdict()).isEqualTo("NO_EXPECTATION");
        assertThat(reviews.reviews(SelectionReviewApi.PENDING, 200))
                .extracting(ReviewView::reviewId)
                .doesNotContain(d.reviewId());
        assertThatThrownBy(() -> reviews.act(new ActCommand(d.reviewId(), true, null, null, null, OPERATOR)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("SEL_REVIEW_NO_RECOMMENDATION");
        reset(sales);
    }

    // ---------------------------------------------------------------- 命中率

    @Test
    @Order(7)
    void hitRateComputedAfter30Days() {
        Listed l = listed(8, "X4 KEEP Hit Lamp", 8, EXPECT, "LIST");
        LocalDateTime paid = now().minusDays(6);
        // 上架后 30 天内卖出 12 件（≥ 预期下沿 10）
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type, split_key,"
                                + " status, flow_code, order_flow_type, flow_version, stage, stage_entered_at, item_amount, pay_amount, paid_at,"
                                + " created_at, updated_at) VALUES (912001, 'X4H1', 'X4HP1', 9, 1, 1, 'PHYSICAL', 'k', 'SHIPPED', 'f', 'NORMAL', 1,"
                                + " 'S', ?, 120.00, 120.00, ?, ?, ?)")
                .params(paid, paid, paid, paid)
                .update();
        jdbc.sql(
                        "INSERT INTO order_item (item_id, order_no, seller_id, product_id, offer_id, title, product_snapshot, offer_snapshot,"
                                + " unit_price, regular_price, price_source, price_version, quantity, item_amount, pay_amount, after_sale_policy,"
                                + " created_at, updated_at) VALUES (922001, 'X4H1', 1, ?, ?, 'Lamp', '{}', '{}', 10.00, 10.00, 'REGULAR', 1, 12,"
                                + " 120.00, 120.00, '{}', ?, ?)")
                .params(l.productId(), l.offerId(), paid, paid)
                .update();
        // 主题由站内来源支撑（来源可信度）
        LocalDateTime now = now();
        jdbc.sql(
                        "INSERT INTO sel_signal (id, source_code, biz_date, dedup_key, kind, text, metric_type, raw_value, evidence, region,"
                                + " observed_at, window_from, window_to, created_at) VALUES (995001, 'internal', ?, 'x4-hit', 'SEARCH_QUERY',"
                                + " 'desk lamp', 'COUNT', 12, '[]', 'US', ?, ?, ?, ?)")
                .params(l.listedAtDate(), now, now, now, now)
                .update();
        jdbc.sql("INSERT INTO sel_topic_signal (topic_id, signal_id, biz_date) VALUES (?, 995001, ?)")
                .params(l.topicId(), l.listedAtDate())
                .update();
        reviews.generateDue();
        ReviewView card = cardOf(l);
        assertThat(card.outcomeLabel()).isNull();

        clock.advance(Duration.ofDays(31));
        try {
            assertThat(reviews.refreshHitRates()).isGreaterThanOrEqualTo(2);
            assertThat(jdbc.sql("SELECT outcome_label FROM sel_listing WHERE id = ?")
                            .param(l.listingId())
                            .query(String.class)
                            .single())
                    .isEqualTo("MET");
            // 卡片之后 30 天没有新订单 → MISSED（AI 当时建议 KEEP，未命中）
            assertThat(reviews.review(card.reviewId()).outcomeLabel()).isEqualTo("MISSED");
            String month = YearMonth.from(card.bizDate()).toString();
            assertThat(count("SELECT COUNT(*) FROM sel_ai_stats WHERE month = ?", month))
                    .isGreaterThan(0);
            Map<String, Object> listing = jdbc.sql(
                            "SELECT total, adopted, ai_evaluated, ai_hits, human_evaluated, human_hits FROM sel_ai_stats"
                                    + " WHERE month = ? AND kind = 'LISTING' AND recommendation = 'LIST'")
                    .param(YearMonth.from(l.listedAtDate()).toString())
                    .query()
                    .singleRow();
            assertThat(((Number) listing.get("ai_hits")).intValue()).isGreaterThanOrEqualTo(1);
            assertThat(((Number) listing.get("human_hits")).intValue()).isGreaterThanOrEqualTo(1);
            AiStatsView stats = reviews.aiStats(3);
            assertThat(stats.months())
                    .anyMatch(
                            s -> s.kind().equals("REVIEW") && s.recommendation().equals("ALL") && s.aiEvaluated() > 0);
            assertThat(stats.sources()).anyMatch(s -> s.sourceCode().equals("internal") && s.met() >= 1);
            assertThat(jdbc.sql("SELECT reliability FROM sel_source_config WHERE source_code = 'internal'")
                            .query(BigDecimal.class)
                            .single())
                    .isNotNull();
        } finally {
            clock.advance(Duration.ofDays(-31));
        }
    }

    // ---------------------------------------------------------------- 开关

    @Test
    @Order(8)
    void disabledFlagBlocks() {
        Listed l = listed(9, "X4 KEEP Off Lamp", 8, EXPECT, "LIST");
        jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'selection.review'")
                .update();
        flags.invalidate();
        try {
            assertThat(reviews.enabled()).isFalse();
            assertThat(reviews.generateDue()).isZero();
            assertThat(reviews.refreshHitRates()).isZero();
            assertThat(count("SELECT COUNT(*) FROM sel_review WHERE listing_id = ?", l.listingId()))
                    .isZero();
            long anyCard = reviews.reviews(SelectionReviewApi.ALL, 1).getFirst().reviewId();
            assertThatThrownBy(() -> reviews.act(new ActCommand(anyCard, false, null, null, null, OPERATOR)))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("SEL_REVIEW_DISABLED");
            assertThat(reviews.aiStats(1).enabled()).isFalse();
        } finally {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'selection.review'")
                    .update();
            flags.invalidate();
        }
    }
}
