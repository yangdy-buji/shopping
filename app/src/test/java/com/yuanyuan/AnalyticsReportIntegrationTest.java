package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.analytics.api.TrafficReportApi;
import com.yuanyuan.analytics.api.TrafficReportApi.ChannelRow;
import com.yuanyuan.analytics.api.TrafficReportApi.Level;
import com.yuanyuan.analytics.api.TrafficReportApi.Model;
import com.yuanyuan.analytics.application.DailyChannelStatsService;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 支付后问卷与流量分析报表（平台 SPI 计划 K3，设计变更 platform-spi #420–#439），MySQL + Redis：
 *
 * <ul>
 *   <li>问卷：一次付款拆成两个子单，以第一个子单号跳过后两个子单都记 SKIPPED、不再展示；再提交 ANA_SURVEY_ANSWERED；他人订单 403；
 *   <li>报表：3 个来源 5 笔子单（含线性两触点）跑日汇总后，渠道表每行的订单数与销售额等于对 ana_order_attribution 直接 GROUP BY 的结果；
 *       毛利只对已发货子单（出库事件 → 账本 COGS 凭证 → 毛利 = 归因收入 − 成本）；
 *   <li>权限：客服角色访问报表 403，自营运营（预置授权）200。
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.messaging.routes.email=capture",
            "shop.buyer.base-url=https://www.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AnalyticsReportIntegrationTest {

    static final long OFFER_A = 7_431L;
    static final long OFFER_B = 7_432L;
    static final String BROWSER_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 Chrome/130.0 Safari/537.36";

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        @Bean
        AccountFlowIntegrationTest.CapturingEmailSender capturingEmailSender() {
            return new AccountFlowIntegrationTest.CapturingEmailSender();
        }

        @Bean
        @Primary
        TradeTestCatalog.Catalog tradeCatalog() {
            return new TradeTestCatalog.Catalog();
        }

        @Bean
        @Primary
        TradeTestCatalog.SwitchableStock switchableStock(ApplicationContext ctx) {
            return new TradeTestCatalog.SwitchableStock(ctx);
        }

        @Bean
        @Primary
        TradeTestDoubles.StubFulfillment testFulfillment() {
            return new TradeTestDoubles.StubFulfillment();
        }

        @Bean
        @Primary
        TradeTestDoubles.StubPromotion testPromotion() {
            return new TradeTestDoubles.StubPromotion();
        }

        @Bean
        @Primary
        TradeTestDoubles.StubTax testTax() {
            return new TradeTestDoubles.StubTax();
        }

        @Bean
        @Primary
        TradeTestDoubles.StubPayment testPayment(com.yuanyuan.common.paytoken.PayTokenSigner signer) {
            return new TradeTestDoubles.StubPayment(signer);
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    AccountFlowIntegrationTest.CapturingEmailSender mail;

    @Autowired
    TradeTestCatalog.Catalog catalog;

    @Autowired
    TradeTestCatalog.SwitchableStock stock;

    @Autowired
    DbFeatureFlags featureFlags;

    @Autowired
    TrafficReportApi reports;

    @Autowired
    DailyChannelStatsService stats;

    @Autowired
    LedgerQueryApi ledger;

    final JsonMapper json = JsonMapper.builder().build();
    final AtomicLong ids = new AtomicLong(9_430_000L);

    @BeforeAll
    void seed() {
        catalog.put(new TradeTestCatalog.Item(OFFER_A, 8_431L, 9_431L, "Linen Apron", "30.00", "Natural"));
        catalog.put(new TradeTestCatalog.Item(OFFER_B, 8_432L, 9_432L, "Oak Spoon", "12.00", "Oak"));
        for (long offer : new long[] {OFFER_A, OFFER_B}) {
            jdbc.sql(
                            "INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed,"
                                    + " defective, safety_stock, in_stock, version, created_at, updated_at)"
                                    + " VALUES (?, 1, ?, ?, 1, 100, 0, 0, 0, 0, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                    .params(offer + 50_000, offer, offer + 1000)
                    .update();
        }
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key IN ('analytics.survey', 'analytics.attribution')")
                .update();
        featureFlags.invalidate();
    }

    // ---------------------------------------------------------------- 问卷

    String surveyParent;

    @Test
    @Order(1)
    void surveySkippableAndOncePerOrder() throws Exception {
        stock.multiWarehouse = true;
        stock.secondWarehouseOffers.add(OFFER_B);
        List<String> orderNos;
        Browser buyer = new Browser();
        try {
            login(buyer, "K3.Buyer@Example.test");
            String address = createAddress(buyer);
            JsonNode page = body(buyer.post(
                    "/api/buyer/v1/checkout/sessions",
                    "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + OFFER_A
                            + "\",\"quantity\":\"1\"},{\"offerId\":\"" + OFFER_B + "\",\"quantity\":\"1\"}],"
                            + "\"addressId\":\"" + address + "\"}"));
            HttpResponse<String> submitted = buyer.post(
                    "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                    TradeFlowIntegrationTest.submitBody(
                            page.get("version").asLong(),
                            TradeFlowIntegrationTest.submitToken(page),
                            TradeFlowIntegrationTest.payOf(page),
                            "tok_success"));
            assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
            JsonNode r = body(submitted);
            surveyParent = r.get("parentOrderNo").asString();
            orderNos = List.of(
                    r.get("orderNos").get(0).asString(),
                    r.get("orderNos").get(1).asString());
        } finally {
            stock.multiWarehouse = false;
        }
        String first = orderNos.get(0);
        String second = orderNos.get(1);

        // 未支付：不展示，提交 ANA_SURVEY_UNAVAILABLE
        assertThat(body(buyer.get(survey(first))).get("show").asBoolean()).isFalse();
        HttpResponse<String> unpaid = buyer.post(survey(first), "{\"answer\":\"FRIEND\"}");
        assertThat(unpaid.statusCode()).as(unpaid.body()).isEqualTo(409);
        assertThat(body(unpaid).get("code").asString()).isEqualTo("ANA_SURVEY_UNAVAILABLE");

        publishPaid(surveyParent);
        await().atMost(Duration.ofSeconds(30))
                .until(() -> count(
                                "SELECT COUNT(*) FROM trade_order WHERE parent_order_no = ? AND paid_at IS NOT NULL",
                                surveyParent)
                        == 2L);

        // 未答：展示
        JsonNode status = body(buyer.get(survey(first)));
        assertThat(status.get("show").asBoolean()).isTrue();
        assertThat(status.get("parentOrderNo").asString()).isEqualTo(surveyParent);

        // 跳过：父单下两个子单各落一行 SKIPPED，同一 Idempotency-Key 重放返回首次结果
        String key = UUID.randomUUID().toString();
        HttpResponse<String> skipped = buyer.send("POST", survey(first), "{\"answer\":\"SKIPPED\"}", key);
        assertThat(skipped.statusCode()).as(skipped.body()).isEqualTo(200);
        assertThat(body(skipped).get("show").asBoolean()).isFalse();
        assertThat(body(skipped).get("answer").asString()).isEqualTo("SKIPPED");
        HttpResponse<String> replay = buyer.send("POST", survey(first), "{\"answer\":\"SKIPPED\"}", key);
        assertThat(replay.statusCode()).as(replay.body()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT order_no, answer FROM ana_order_survey WHERE parent_order_no = ? ORDER BY order_no")
                        .param(surveyParent)
                        .query((rs, i) -> rs.getString(1) + ":" + rs.getString(2))
                        .list())
                .containsExactlyInAnyOrder(first + ":SKIPPED", second + ":SKIPPED");

        // 之后不再展示（父单下任一子单号都一样）；再提交 ANA_SURVEY_ANSWERED
        JsonNode after = body(buyer.get(survey(second)));
        assertThat(after.get("show").asBoolean()).isFalse();
        assertThat(after.get("answer").asString()).isEqualTo("SKIPPED");
        HttpResponse<String> again = buyer.post(survey(second), "{\"answer\":\"FRIEND\"}");
        assertThat(again.statusCode()).as(again.body()).isEqualTo(409);
        assertThat(body(again).get("code").asString()).isEqualTo("ANA_SURVEY_ANSWERED");
        assertThat(count("SELECT COUNT(*) FROM ana_order_survey WHERE parent_order_no = ?", surveyParent))
                .isEqualTo(2L);

        // 他人订单：403
        Browser other = new Browser();
        login(other, "K3.Other@Example.test");
        HttpResponse<String> foreign = other.get(survey(first));
        assertThat(foreign.statusCode()).as(foreign.body()).isEqualTo(403);
        assertThat(body(foreign).get("code").asString()).isEqualTo("ANA_SURVEY_FORBIDDEN");
        HttpResponse<String> foreignPost = other.post(survey(first), "{\"answer\":\"FRIEND\"}");
        assertThat(foreignPost.statusCode()).as(foreignPost.body()).isEqualTo(403);
        // 不存在的订单号同样 403（不泄露订单号是否存在）
        assertThat(other.get(survey("S000000000000")).statusCode()).isEqualTo(403);

        // 开关关闭：不展示
        jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'analytics.survey'")
                .update();
        featureFlags.invalidate();
        try {
            assertThat(body(buyer.get(survey(first))).get("show").asBoolean()).isFalse();
        } finally {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'analytics.survey'")
                    .update();
            featureFlags.invalidate();
        }

        // 自报来源与自动归因并排：两个子单都是 SKIPPED，自动归因为 direct（没有触点）
        await().atMost(Duration.ofSeconds(30))
                .until(() -> count(
                                "SELECT COUNT(*) FROM ana_order_attribution a JOIN ana_order_survey s ON s.order_no = a.order_no"
                                        + " WHERE s.parent_order_no = ? AND a.model = 'LAST_NON_DIRECT'",
                                surveyParent)
                        == 2L);
        LocalDate today = stats.today();
        assertThat(reports.selfReported(today, today)).anySatisfy(row -> {
            assertThat(row.answer()).isEqualTo("SKIPPED");
            assertThat(row.autoSource()).isEqualTo("direct");
            assertThat(row.orders()).isEqualTo(2L);
        });
    }

    // ---------------------------------------------------------------- 报表

    @Test
    @Order(2)
    void reportMatchesAttributionTable() throws Exception {
        LocalDate day = stats.today().minusDays(3);
        LocalDateTime base = DailyChannelStatsService.startOf(day).plusHours(3);

        // 触点（访问）：pinterest 3、instagram 2、google 1
        touch(base, "pinterest", "social", "bf_kitchen", "pv_a1", 3);
        touch(base, "instagram", "social", "bf_kitchen", null, 2);
        touch(base, "google", "organic", null, null, 1);
        // 短链点击：pinterest 帖子 7 次真人、2 次机器人
        long link = ids.incrementAndGet();
        jdbc.sql(
                        "INSERT INTO ana_short_link (id, code, target_url, utm, status, created_by, created_at, updated_at, version)"
                                + " VALUES (?, 'k3Lnk1', 'https://www.example.test/p/1',"
                                + " '{\"utm_source\":\"Pinterest\",\"utm_medium\":\"social\",\"utm_campaign\":\"bf_kitchen\","
                                + "\"utm_content\":\"pv_a1\"}', 'ACTIVE', 1, ?, ?, 0)")
                .params(link, base, base)
                .update();
        jdbc.sql("INSERT INTO ana_link_click_hourly (short_link_id, hour, device_class, clicks, bot_clicks, updated_at)"
                        + " VALUES (?, ?, 'MOBILE', 7, 2, ?)")
                .params(link, base.withMinute(0), base)
                .update();

        // 5 笔子单：K3O1 pinterest（首单）；K3O2 最后非直接 pinterest、首次 instagram、线性两触点各半；K3O3 instagram；
        // K3O4 google（首单）；K3O5 google。另有一笔前一天的 K3O0（不应计入）。
        attr("K3O1", base, 901L, true, "40.00", new Object[][] {
            {"LAST_NON_DIRECT", "pinterest", "social", "bf_kitchen", "pv_a1", "1"},
            {"FIRST", "pinterest", "social", "bf_kitchen", "pv_a1", "1"},
            {"LINEAR", "pinterest", "social", "bf_kitchen", "pv_a1", "1"}
        });
        attr("K3O2", base.plusMinutes(5), 902L, false, "25.00", new Object[][] {
            {"LAST_NON_DIRECT", "pinterest", "social", "bf_kitchen", "pv_a1", "1"},
            {"FIRST", "instagram", "social", "bf_kitchen", null, "1"},
            {"LINEAR", "instagram", "social", "bf_kitchen", null, "0.5"},
            {"LINEAR", "pinterest", "social", "bf_kitchen", "pv_a1", "0.5"}
        });
        attr("K3O3", base.plusMinutes(10), 903L, false, "18.00", new Object[][] {
            {"LAST_NON_DIRECT", "instagram", "social", "bf_kitchen", null, "1"},
            {"FIRST", "instagram", "social", "bf_kitchen", null, "1"},
            {"LINEAR", "instagram", "social", "bf_kitchen", null, "1"}
        });
        attr("K3O4", base.plusMinutes(15), 904L, true, "60.00", new Object[][] {
            {"LAST_NON_DIRECT", "google", "organic", null, null, "1"},
            {"FIRST", "google", "organic", null, null, "1"},
            {"LINEAR", "google", "organic", null, null, "1"}
        });
        attr("K3O5", base.plusMinutes(20), 905L, false, "9.99", new Object[][] {
            {"LAST_NON_DIRECT", "google", "organic", null, null, "1"},
            {"FIRST", "google", "organic", null, null, "1"},
            {"LINEAR", "google", "organic", null, null, "1"}
        });
        attr("K3O0", base.minusDays(1), 906L, false, "99.00", new Object[][] {
            {"LAST_NON_DIRECT", "pinterest", "social", "bf_kitchen", "pv_a1", "1"},
            {"FIRST", "pinterest", "social", "bf_kitchen", "pv_a1", "1"},
            {"LINEAR", "pinterest", "social", "bf_kitchen", "pv_a1", "1"}
        });

        // K3O1 出库（成本 10.00）并全部发出：结算记 COGS 凭证（包裹号），分析记包裹与发货时间
        Instant shippedAt = Instant.now().minus(Duration.ofHours(1));
        tx.executeWithoutResult(s -> {
            publisher.publishEvent(new PackageShipped(
                    UUID.randomUUID().toString(),
                    "K3PKG1",
                    shippedAt,
                    "K3O1",
                    "K3P1",
                    901L,
                    1L,
                    "K3D1",
                    "K3PKG1",
                    "USPS",
                    "GROUND",
                    "9400K3",
                    null,
                    null,
                    null,
                    shippedAt,
                    List.of(new PackageLineBrief(
                            1L,
                            OFFER_A,
                            9_431L,
                            "Linen Apron",
                            Quantity.of(1),
                            new BigDecimal("10.0000"),
                            Money.usd("10.00"))),
                    "self.vsmall.2c"));
            publisher.publishEvent(new OrderShipped(
                    UUID.randomUUID().toString(),
                    "K3O1",
                    shippedAt,
                    "K3O1",
                    "K3P1",
                    901L,
                    1L,
                    List.of("K3D1"),
                    shippedAt,
                    true,
                    DeliveryBy.PLATFORM,
                    "self.vsmall.2c"));
        });
        await().atMost(Duration.ofSeconds(30))
                .until(() -> !ledger.journalsByBiz("COGS", "K3PKG1").isEmpty()
                        && count("SELECT COUNT(*) FROM ana_order_package WHERE order_no = 'K3O1'") == 1L
                        && count(
                                        "SELECT COUNT(*) FROM ana_order_anon WHERE order_no = 'K3O1' AND shipped_at IS NOT NULL")
                                == 1L);
        assertThat(stats.fillMargins()).contains(day);
        assertThat(jdbc.sql(
                                "SELECT margin FROM ana_order_attribution WHERE order_no = 'K3O1' AND model = 'LAST_NON_DIRECT'")
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("30.00");
        // 未发货的子单毛利为空
        assertThat(count("SELECT COUNT(*) FROM ana_order_attribution WHERE order_no = 'K3O2' AND margin IS NULL"))
                .isEqualTo(4L);

        stats.recompute(day.minusDays(1));
        stats.recompute(day);
        stats.recompute(day); // 重算幂等

        LocalDateTime from = DailyChannelStatsService.startOf(day);
        LocalDateTime to = DailyChannelStatsService.startOf(day.plusDays(1));
        for (Model model : Model.values()) {
            for (Level level : Level.values()) {
                Map<String, BigDecimal[]> expected = directGroupBy(model, level, from, to);
                Map<String, BigDecimal[]> actual = new HashMap<>();
                for (ChannelRow r : reports.channels(day, day, model, level)) {
                    if (r.orders().signum() > 0) {
                        actual.put(
                                key(r.source(), r.medium(), r.campaign(), r.content()),
                                new BigDecimal[] {r.orders(), r.revenue().amount()});
                    }
                }
                assertThat(actual.keySet()).as(model + "/" + level).isEqualTo(expected.keySet());
                expected.forEach((k, v) -> {
                    assertThat(actual.get(k)[0])
                            .as(model + "/" + level + " orders " + k)
                            .isEqualByComparingTo(v[0]);
                    assertThat(actual.get(k)[1])
                            .as(model + "/" + level + " revenue " + k)
                            .isEqualByComparingTo(v[1]);
                });
            }
        }

        // 点击、访问、新客、毛利（最后非直接、按来源）
        Map<String, ChannelRow> bySource = new HashMap<>();
        reports.channels(day, day, Model.LAST_NON_DIRECT, Level.SOURCE).forEach(r -> bySource.put(r.source(), r));
        ChannelRow pin = bySource.get("pinterest");
        assertThat(pin.clicks()).isEqualTo(7L);
        assertThat(pin.sessions()).isEqualTo(3L);
        assertThat(pin.orders()).isEqualByComparingTo("2");
        assertThat(pin.revenue()).isEqualTo(Money.usd("65.00"));
        assertThat(pin.margin()).isEqualTo(Money.usd("30.00"));
        assertThat(pin.marginOrders()).isEqualByComparingTo("1");
        assertThat(pin.newCustomers()).isEqualTo(1L);
        assertThat(bySource.get("instagram").margin()).isNull();
        assertThat(bySource.get("instagram").sessions()).isEqualTo(2L);
        assertThat(bySource.get("google").newCustomers()).isEqualTo(1L);
        assertThat(bySource.get("google").revenue()).isEqualTo(Money.usd("69.99"));

        // 折线：当天合计等于各来源之和；前一天只有 K3O0
        List<TrafficReportApi.DailyPoint> points = reports.daily(day.minusDays(1), day, Model.LAST_NON_DIRECT);
        assertThat(points).hasSize(2);
        assertThat(points.get(0).revenue()).isEqualTo(Money.usd("99.00"));
        assertThat(points.get(1).revenue()).isEqualTo(Money.usd("152.99"));
        assertThat(points.get(1).sessions()).isEqualTo(6L);
    }

    // ---------------------------------------------------------------- 权限

    @Test
    @Order(3)
    void noPermissionGets403() throws Exception {
        var admin = AftersaleFlowIntegrationTest.AdminClient.login(port, "admin@example.test", "Test-Admin-Password-1");
        LocalDate today = stats.today();
        String channels = "/api/admin/v1/analytics/channels?from=" + today.minusDays(7) + "&to=" + today;
        var cs = staff(admin, "k3cs", "4");
        for (String path : List.of(
                channels,
                "/api/admin/v1/analytics/daily?from=" + today + "&to=" + today,
                "/api/admin/v1/analytics/self-reported?from=" + today + "&to=" + today,
                "/api/admin/v1/analytics/funnel?from=" + today + "&to=" + today,
                "/api/admin/v1/analytics/short-links")) {
            HttpResponse<String> denied = cs.send("GET", path, null);
            assertThat(denied.statusCode()).as(path + " → " + denied.body()).isEqualTo(403);
        }
        // 自营运营（预置角色 2，V202612229318 授权）可看报表与短链
        var ops = staff(admin, "k3ops", "2");
        assertThat(ops.send("GET", channels + "&model=LINEAR&level=CONTENT", null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(ops.send("GET", "/api/admin/v1/analytics/short-links", null).statusCode())
                .isEqualTo(200);
        JsonNode funnel = ops.ok("GET", "/api/admin/v1/analytics/funnel?from=" + today + "&to=" + today, null);
        assertThat(funnel.get("connected").asBoolean()).isFalse();
        // 日期范围不合法 400
        HttpResponse<String> bad =
                ops.send("GET", "/api/admin/v1/analytics/channels?from=" + today + "&to=" + today.minusDays(1), null);
        assertThat(bad.statusCode()).as(bad.body()).isEqualTo(400);
        assertThat(json.readTree(bad.body()).get("code").asString()).isEqualTo("ANA_REPORT_RANGE_INVALID");
    }

    // ---------------------------------------------------------------- 工具

    /** 测试里的对照查询：直接对归因表按层级 GROUP BY（订单数 = 权重和）。 */
    Map<String, BigDecimal[]> directGroupBy(Model model, Level level, LocalDateTime from, LocalDateTime to) {
        String campaign = level == Level.SOURCE ? "''" : "COALESCE(campaign, '')";
        String content = level == Level.CONTENT ? "COALESCE(content, '')" : "''";
        Map<String, BigDecimal[]> out = new HashMap<>();
        jdbc.sql("SELECT source, COALESCE(medium, '') AS medium, " + campaign + " AS campaign, " + content
                        + " AS content, SUM(weight) AS orders, SUM(revenue) AS revenue FROM ana_order_attribution"
                        + " WHERE model = ? AND paid_at >= ? AND paid_at < ?"
                        + " GROUP BY source, COALESCE(medium, ''), " + campaign + ", " + content)
                .params(model.name(), from, to)
                .query((rs, i) -> out.put(
                        key(
                                rs.getString("source"),
                                rs.getString("medium"),
                                rs.getString("campaign"),
                                rs.getString("content")),
                        new BigDecimal[] {rs.getBigDecimal("orders"), rs.getBigDecimal("revenue")}))
                .list();
        return out;
    }

    static String key(String source, String medium, String campaign, String content) {
        return source + "|" + medium + "|" + campaign + "|" + content;
    }

    void touch(LocalDateTime at, String source, String medium, String campaign, String content, int n) {
        for (int i = 0; i < n; i++) {
            jdbc.sql("INSERT INTO ana_touchpoint (id, anon_id, user_id, occurred_at, source, medium, campaign, content,"
                            + " short_link_id, referrer_host, landing_type, is_direct, created_at)"
                            + " VALUES (?, ?, NULL, ?, ?, ?, ?, ?, NULL, NULL, 'PRODUCT', 0, ?)")
                    .params(
                            ids.incrementAndGet(),
                            "k3anon" + ids.get() + "-000000000",
                            at.plusMinutes(i),
                            source,
                            medium,
                            campaign,
                            content,
                            at)
                    .update();
        }
    }

    /** 一个子单的归因快照与归因行；rows：model, source, medium, campaign, content, weight（收入按权重分摊）。 */
    void attr(String orderNo, LocalDateTime paidAt, long userId, boolean firstOrder, String revenue, Object[][] rows) {
        jdbc.sql(
                        "INSERT INTO ana_order_anon (order_no, parent_order_no, anon_id, user_id, biz_code, first_order, paid_at,"
                                + " created_at) VALUES (?, ?, NULL, ?, 'self.vsmall.2c', ?, ?, ?)")
                .params(orderNo, "P" + orderNo, userId, firstOrder ? 1 : 0, paidAt, paidAt)
                .update();
        BigDecimal total = new BigDecimal(revenue);
        for (Object[] r : rows) {
            BigDecimal weight = new BigDecimal((String) r[5]);
            jdbc.sql(
                            "INSERT INTO ana_order_attribution (id, order_no, model, touchpoint_id, source, medium, campaign, content,"
                                    + " weight, revenue, currency, margin, biz_code, paid_at, created_at)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'USD', NULL, 'self.vsmall.2c', ?, ?)")
                    .params(
                            ids.incrementAndGet(),
                            orderNo,
                            r[0],
                            ids.get(),
                            r[1],
                            r[2],
                            r[3],
                            r[4],
                            weight,
                            total.multiply(weight).setScale(2, java.math.RoundingMode.DOWN),
                            paidAt,
                            paidAt)
                    .update();
        }
    }

    String survey(String orderNo) {
        return "/api/buyer/v1/orders/" + orderNo + "/source-survey";
    }

    AftersaleFlowIntegrationTest.AdminClient staff(
            AftersaleFlowIntegrationTest.AdminClient admin, String name, String roleId) throws Exception {
        String email = name + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        JsonNode created = admin.ok(
                "POST",
                "/api/admin/v1/system/accounts",
                "{\"loginEmail\":\"" + email + "\",\"name\":\"" + name + "\",\"roleIds\":[\"" + roleId + "\"]}");
        return AftersaleFlowIntegrationTest.AdminClient.login(
                port, email, created.get("initialPassword").asString());
    }

    void publishPaid(String parent) {
        BigDecimal amount = jdbc.sql("SELECT total_pay_amount FROM parent_order WHERE parent_order_no = ?")
                .param(parent)
                .query(BigDecimal.class)
                .single();
        tx.executeWithoutResult(s -> publisher.publishEvent(new PaySucceeded(
                UUID.randomUUID().toString(),
                parent,
                Instant.now(),
                "PAY" + parent,
                parent,
                "NORMAL",
                "BUYER",
                "TXN-" + parent,
                Money.usd(amount),
                "STRIPE",
                "CARD",
                "ch_" + parent,
                "visa",
                "4242",
                null,
                Instant.now(),
                "self.vsmall.2c")));
    }

    long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    String createAddress(Browser b) throws Exception {
        HttpResponse<String> r = b.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Ann Buyer\",\"phone\":\"+15125550100\",\"country\":\"US\","
                        + "\"region\":\"TX\",\"city\":\"Austin\",\"line1\":\"1 Main St\",\"postalCode\":\"78701\"},"
                        + "\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    String login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code =
                AccountFlowIntegrationTest.match(mail.last(email.toLowerCase()).subject(), "(\\d{6})");
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    /** 一个浏览器：独立 Cookie 存储，写请求自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("User-Agent", BROWSER_UA)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, null);
        }

        HttpResponse<String> send(String method, String path, String body, String idempotencyKey) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
                get("/api/buyer/v1/auth/providers");
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", BROWSER_UA)
                    .header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"))
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            if (idempotencyKey != null) {
                b.header("Idempotency-Key", idempotencyKey);
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals(name) && !c.getValue().isEmpty())
                    .map(HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }
    }
}
