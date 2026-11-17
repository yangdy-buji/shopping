package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.user.api.ConsentApi;
import com.yuanyuan.user.api.ConsentPurpose;
import com.yuanyuan.user.api.ConsentSource;
import com.yuanyuan.user.api.ConsentStatus;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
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
 * 流量分析（平台 SPI 计划 K1，设计变更 platform-spi #400–#419），MySQL + Redis，开关打开：
 *
 * <ul>
 *   <li>带 UTM 的落地触点（买家站服务端转发，不带 CSRF 令牌）→ 登录合并 → 同一匿名 id（Cookie yy_aid）下单并支付 → 归因表三行，来源与 UTM 一致；
 *   <li>短链：后台新建（Idempotency-Key）→ GET /go/{code} 302、Location 带 utm_id、无 Set-Cookie，点击按小时累加，机器人另计；
 *   <li>外域与 http 目标无法创建（ANA_TARGET_NOT_ALLOWED）；
 *   <li>退出追踪（分析 DENIED，来源 GPC；Sec-GPC 请求头；同意回写带 yy_aid）的访客不产生触点；
 *   <li>同一 OrderPaid 重复投递，归因行数不变。
 * </ul>
 *
 * 商品、运费、营销、税、支付用交易集成测试的替身（{@link TradeTestCatalog}、{@link TradeTestDoubles}）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.messaging.routes.email=capture",
            "shop.buyer.base-url=https://www.example.test",
            "shop.analytics.go-base-url=https://go.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AnalyticsAttributionIntegrationTest {

    static final long OFFER = 7_401L;
    static final String AID = "k1AnonVisitor_0000000001";
    static final String BROWSER_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 Chrome/130.0 Safari/537.36";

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

        @Bean
        PaidEvents paidEvents() {
            return new PaidEvents();
        }
    }

    static class PaidEvents {
        final List<OrderPaid> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(OrderPaid e) {
            received.add(e);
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
    DbFeatureFlags featureFlags;

    @Autowired
    ConsentApi consents;

    @Autowired
    PaidEvents paid;

    final JsonMapper json = JsonMapper.builder().build();
    String paidOrderNo;

    @BeforeAll
    void seed() {
        catalog.put(new TradeTestCatalog.Item(OFFER, 8_401L, 9_401L, "Bamboo Cutting Board", "40.00", "Natural"));
        jdbc.sql(
                        "INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed, defective,"
                                + " safety_stock, in_stock, version, created_at, updated_at)"
                                + " VALUES (?, 1, ?, ?, 1, 100, 0, 0, 0, 0, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(OFFER + 50_000, OFFER, OFFER + 1000)
                .update();
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key IN"
                        + " ('analytics.touchpoint', 'analytics.attribution', 'analytics.shortlink')")
                .update();
        featureFlags.invalidate();
    }

    // ---------------------------------------------------------------- 触点 → 下单 → 归因

    @Test
    @Order(1)
    void utmVisitThenPaidOrderWritesThreeModels() throws Exception {
        Browser buyer = new Browser();
        buyer.setCookie("yy_aid", AID);
        // 买家站服务端转发：不带会话与 CSRF 令牌
        JsonNode tp = touch(AID, null, "pinterest", "social", "bf2026_kitchen", "pv_8f3a2c", "www.pinterest.com");
        assertThat(tp.get("tracking").asBoolean()).isTrue();
        assertThat(tp.get("recorded").asBoolean()).isTrue();
        // 30 分钟内同一来源只记一次
        assertThat(touch(AID, null, "pinterest", "social", "bf2026_kitchen", "pv_8f3a2c", null)
                        .get("recorded")
                        .asBoolean())
                .isFalse();
        // 站内跳转不产生触点
        assertThat(touch(AID, null, null, null, null, null, "www.example.test")
                        .get("recorded")
                        .asBoolean())
                .isFalse();
        assertThat(count("SELECT COUNT(*) FROM ana_touchpoint WHERE anon_id = ?", AID))
                .isEqualTo(1L);

        // 登录合并：该匿名 id 的触点归到用户
        String userId = login(buyer, "K1.Buyer@Example.test");
        assertThat(count(
                        "SELECT COUNT(*) FROM ana_touchpoint WHERE anon_id = ? AND user_id = ?",
                        AID,
                        Long.parseLong(userId)))
                .isEqualTo(1L);

        // 同一匿名 id（Cookie yy_aid）下单：子单 ext_attrs 保存 plat.anon_id
        String address = createAddress(buyer);
        JsonNode page = body(buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + OFFER
                        + "\",\"quantity\":\"1\"}],\"addressId\":\"" + address + "\"}"));
        HttpResponse<String> submitted = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                TradeFlowIntegrationTest.submitBody(
                        page.get("version").asLong(),
                        TradeFlowIntegrationTest.submitToken(page),
                        TradeFlowIntegrationTest.payOf(page),
                        "tok_success"));
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
        JsonNode r = body(submitted);
        String parent = r.get("parentOrderNo").asString();
        paidOrderNo = r.get("orderNos").get(0).asString();
        assertThat(jdbc.sql(
                                "SELECT JSON_UNQUOTE(JSON_EXTRACT(ext_attrs, '$.\"plat.anon_id\"')) FROM trade_order WHERE order_no = ?")
                        .param(paidOrderNo)
                        .query(String.class)
                        .single())
                .isEqualTo(AID);

        publishPaid(parent);
        await().atMost(Duration.ofSeconds(30))
                .until(() -> count("SELECT COUNT(*) FROM ana_order_attribution WHERE order_no = ?", paidOrderNo) == 3L);
        List<Map<String, Object>> rows = jdbc.sql(
                        "SELECT model, touchpoint_id, source, medium, campaign, content, weight, revenue, currency, biz_code"
                                + " FROM ana_order_attribution WHERE order_no = ? ORDER BY model")
                .param(paidOrderNo)
                .query()
                .listOfRows();
        assertThat(rows).extracting(m -> m.get("model")).containsExactly("FIRST", "LAST_NON_DIRECT", "LINEAR");
        String bizCode = jdbc.sql("SELECT biz_code FROM trade_order WHERE order_no = ?")
                .param(paidOrderNo)
                .query(String.class)
                .single();
        assertThat(bizCode).isNotBlank();
        BigDecimal weights = BigDecimal.ZERO;
        for (Map<String, Object> row : rows) {
            assertThat(row.get("touchpoint_id")).isNotNull();
            assertThat(row.get("source")).isEqualTo("pinterest");
            assertThat(row.get("medium")).isEqualTo("social");
            assertThat(row.get("campaign")).isEqualTo("bf2026_kitchen");
            assertThat(row.get("content")).isEqualTo("pv_8f3a2c");
            assertThat(row.get("biz_code")).isEqualTo(bizCode);
            assertThat((BigDecimal) row.get("revenue")).isEqualByComparingTo("40.00");
            assertThat(row.get("currency")).isEqualTo("USD");
            if ("LINEAR".equals(row.get("model"))) {
                weights = weights.add((BigDecimal) row.get("weight"));
            }
        }
        assertThat(weights).isEqualByComparingTo("1");
        assertThat(jdbc.sql("SELECT anon_id FROM ana_order_anon WHERE order_no = ?")
                        .param(paidOrderNo)
                        .query(String.class)
                        .single())
                .isEqualTo(AID);
    }

    @Test
    @Order(2)
    void replayedOrderPaidIsIdempotent() throws Exception {
        OrderPaid original = paid.received.stream()
                .filter(e -> e.bizNo().equals(paidOrderNo))
                .findFirst()
                .orElseThrow();
        // 原样重投（同一 eventId，消费登记拦下）与换 eventId 的重复事件（已有归因行，跳过）
        String otherId = UUID.randomUUID().toString();
        tx.executeWithoutResult(s -> publisher.publishEvent(original));
        tx.executeWithoutResult(s -> publisher.publishEvent(withEventId(original, otherId)));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count(
                                "SELECT COUNT(*) FROM consumed_event WHERE consumer = 'analytics.attribution' AND event_id = ?",
                                otherId)
                        == 1L);
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM event_publication WHERE completion_date IS NULL"
                                + " AND listener_id LIKE '%OrderAttributionService%'")
                        == 0L);
        assertThat(count("SELECT COUNT(*) FROM ana_order_attribution WHERE order_no = ?", paidOrderNo))
                .isEqualTo(3L);
        assertThat(count("SELECT COUNT(*) FROM ana_order_anon WHERE order_no = ?", paidOrderNo))
                .isEqualTo(1L);
    }

    // ---------------------------------------------------------------- 短链

    @Test
    @Order(3)
    void shortLinkRedirects302AndCountsClick() throws Exception {
        Browser admin = admin();
        String req = "{\"targetUrl\":\"https://www.example.test/p/bamboo-board-9401\",\"utmSource\":\"Instagram\","
                + "\"utmMedium\":\"social\",\"utmCampaign\":\"bf2026_kitchen\",\"utmContent\":\"pv_8f3a2c\"}";
        HttpResponse<String> created = admin.send("POST", "/api/admin/v1/analytics/short-links", req, "k1-link-0001");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        JsonNode link = body(created);
        String code = link.get("code").asString();
        assertThat(code).matches("[A-Za-z0-9]{6}");
        assertThat(link.get("shortUrl").asString()).isEqualTo("https://go.example.test/" + code);
        // Idempotency-Key 重试返回同一条
        JsonNode replay = body(admin.send("POST", "/api/admin/v1/analytics/short-links", req, "k1-link-0001"));
        assertThat(replay.get("id").asString()).isEqualTo(link.get("id").asString());
        assertThat(count("SELECT COUNT(*) FROM ana_short_link")).isEqualTo(1L);

        HttpClient bare = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpResponse<String> go = bare.send(
                HttpRequest.newBuilder(uri("/go/" + code))
                        .header("User-Agent", BROWSER_UA)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(go.statusCode()).isEqualTo(302);
        String location = go.headers().firstValue("Location").orElseThrow();
        assertThat(location)
                .startsWith("https://www.example.test/p/bamboo-board-9401?")
                .contains("utm_source=instagram")
                .contains("utm_campaign=bf2026_kitchen")
                .contains("utm_id=sl_" + code);
        assertThat(go.headers().allValues("Set-Cookie")).isEmpty();
        long linkId = Long.parseLong(link.get("id").asString());
        await().atMost(Duration.ofSeconds(10))
                .until(() -> count(
                                "SELECT COALESCE(SUM(clicks), 0) FROM ana_link_click_hourly WHERE short_link_id = ?",
                                linkId)
                        == 1L);

        HttpResponse<String> bot = bare.send(
                HttpRequest.newBuilder(uri("/go/" + code))
                        .header("User-Agent", "Pinterestbot/1.0 (+http://www.pinterest.com/bot.html)")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(bot.statusCode()).isEqualTo(302);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> count(
                                "SELECT COALESCE(SUM(bot_clicks), 0) FROM ana_link_click_hourly WHERE short_link_id = ?",
                                linkId)
                        == 1L);
        assertThat(count("SELECT COALESCE(SUM(clicks), 0) FROM ana_link_click_hourly WHERE short_link_id = ?", linkId))
                .isEqualTo(1L);
        assertThat(jdbc.sql("SELECT device_class FROM ana_link_click_hourly WHERE short_link_id = ? AND clicks = 1")
                        .param(linkId)
                        .query(String.class)
                        .single())
                .isEqualTo("DESKTOP");

        // 落地后带 utm_id 的触点关联到短链
        assertThat(touch(
                                "k1AnonVisitor_0000000009",
                                null,
                                "instagram",
                                "social",
                                "bf2026_kitchen",
                                "pv_8f3a2c",
                                null,
                                "sl_" + code)
                        .get("recorded")
                        .asBoolean())
                .isTrue();
        assertThat(count(
                        "SELECT COUNT(*) FROM ana_touchpoint WHERE anon_id = 'k1AnonVisitor_0000000009' AND short_link_id = ?",
                        linkId))
                .isEqualTo(1L);

        // 不存在与停用：302 到首页、不计点击
        HttpResponse<String> missing = bare.send(
                HttpRequest.newBuilder(uri("/go/ZZZZ99"))
                        .header("User-Agent", BROWSER_UA)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(missing.statusCode()).isEqualTo(302);
        assertThat(missing.headers().firstValue("Location")).contains("https://www.example.test/");
        HttpResponse<String> disabled =
                admin.send("POST", "/api/admin/v1/analytics/short-links/" + linkId + "/disable", null, null);
        assertThat(body(disabled).get("status").asString()).isEqualTo("DISABLED");
        HttpResponse<String> afterDisable = bare.send(
                HttpRequest.newBuilder(uri("/go/" + code))
                        .header("User-Agent", BROWSER_UA)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(afterDisable.headers().firstValue("Location")).contains("https://www.example.test/");
        Thread.sleep(500);
        assertThat(count("SELECT COALESCE(SUM(clicks), 0) FROM ana_link_click_hourly WHERE short_link_id = ?", linkId))
                .isEqualTo(1L);
        JsonNode listed = body(admin.get("/api/admin/v1/analytics/short-links"));
        assertThat(listed.get(0).get("clicks").asLong()).isEqualTo(1L);
        assertThat(listed.get(0).get("botClicks").asLong()).isEqualTo(1L);
    }

    @Test
    @Order(4)
    void shortLinkToForeignHostRejected() throws Exception {
        Browser admin = admin();
        long before = count("SELECT COUNT(*) FROM ana_short_link");
        for (String target : List.of(
                "https://evil.example.com/x", "http://www.example.test/p/x", "https://www.example.test@evil.com/")) {
            HttpResponse<String> r = admin.send(
                    "POST", "/api/admin/v1/analytics/short-links", "{\"targetUrl\":\"" + target + "\"}", null);
            assertThat(r.statusCode()).as(target).isEqualTo(400);
            assertThat(body(r).get("code").asString()).isEqualTo("ANA_TARGET_NOT_ALLOWED");
        }
        assertThat(count("SELECT COUNT(*) FROM ana_short_link")).isEqualTo(before);
    }

    // ---------------------------------------------------------------- 退出追踪

    @Test
    @Order(5)
    void optedOutVisitorProducesNoTouchpoint() throws Exception {
        String denied = "k1AnonVisitor_0000000002";
        consents.record(new ConsentApi.RecordConsentCommand(
                null,
                ConsentApi.SUBJECT_VISITOR,
                denied,
                ConsentPurpose.ANALYTICS,
                ConsentStatus.DENIED,
                ConsentSource.GPC,
                "cookie-v1",
                null,
                null));
        JsonNode r = touch(denied, null, "pinterest", "social", "c1", null, null);
        assertThat(r.get("tracking").asBoolean()).isFalse();
        assertThat(r.get("recorded").asBoolean()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM ana_touchpoint WHERE anon_id = ?", denied))
                .isZero();

        // 请求带 Sec-GPC: 1
        String gpc = "k1AnonVisitor_0000000003";
        assertThat(touch(gpc, "1", "pinterest", "social", "c1", null, null)
                        .get("recorded")
                        .asBoolean())
                .isFalse();
        assertThat(count("SELECT COUNT(*) FROM ana_touchpoint WHERE anon_id = ?", gpc))
                .isZero();

        // 访客在同意层拒绝分析：回写时把 yy_aid 一并记为退出（待定 K1-2）
        String viaBanner = "k1AnonVisitor_0000000004";
        Browser visitor = new Browser();
        visitor.setCookie("yy_aid", viaBanner);
        HttpResponse<String> saved = visitor.post(
                "/api/buyer/v1/privacy/consents",
                "{\"visitorId\":\"v-k1-banner-0001\",\"analytics\":false,\"advertising\":false,\"textVersion\":\"cookie-v1\"}");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        assertThat(touch(viaBanner, null, "pinterest", "social", "c1", null, null)
                        .get("recorded")
                        .asBoolean())
                .isFalse();
        assertThat(count("SELECT COUNT(*) FROM ana_touchpoint WHERE anon_id = ?", viaBanner))
                .isZero();

        // 没有同意记录：按退出制照常记录（用户决定 2026-11-17）
        assertThat(touch("k1AnonVisitor_0000000005", null, null, null, null, null, "www.google.com")
                        .get("recorded")
                        .asBoolean())
                .isTrue();
    }

    @Test
    @Order(6)
    void flagOffRecordsNothing() throws Exception {
        jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'analytics.touchpoint'")
                .update();
        featureFlags.invalidate();
        try {
            JsonNode r = touch("k1AnonVisitor_0000000006", null, "pinterest", "social", "c1", null, null);
            assertThat(r.get("tracking").asBoolean()).isFalse();
            assertThat(count("SELECT COUNT(*) FROM ana_touchpoint WHERE anon_id = 'k1AnonVisitor_0000000006'"))
                    .isZero();
        } finally {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'analytics.touchpoint'")
                    .update();
            featureFlags.invalidate();
        }
    }

    // ---------------------------------------------------------------- 工具

    JsonNode touch(
            String anonId,
            String secGpc,
            String source,
            String medium,
            String campaign,
            String content,
            String referrerHost)
            throws Exception {
        return touch(anonId, secGpc, source, medium, campaign, content, referrerHost, null);
    }

    JsonNode touch(
            String anonId,
            String secGpc,
            String source,
            String medium,
            String campaign,
            String content,
            String referrerHost,
            String utmId)
            throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("anonId", anonId);
        body.put("utmSource", source);
        body.put("utmMedium", medium);
        body.put("utmCampaign", campaign);
        body.put("utmContent", content);
        body.put("utmId", utmId);
        body.put("referrerHost", referrerHost);
        body.put("landingType", "PRODUCT");
        body.put("occurredAt", Instant.now().toString());
        HttpRequest.Builder b = HttpRequest.newBuilder(uri("/api/buyer/v1/analytics/touchpoints"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (secGpc != null) {
            b.header("Sec-GPC", secGpc);
        }
        HttpResponse<String> r = HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r);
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
                Instant.now())));
    }

    static OrderPaid withEventId(OrderPaid e, String eventId) {
        return new OrderPaid(
                eventId,
                e.bizNo(),
                e.occurredAt(),
                e.parentOrderNo(),
                e.orderCountInParent(),
                e.userId(),
                e.sellerId(),
                e.fulfillmentType(),
                e.payNo(),
                e.channelChargeId(),
                e.payAmount(),
                e.paidAt(),
                e.details(),
                e.lines(),
                e.itemAmount(),
                e.discountAmount(),
                e.freightAmount(),
                e.taxAmount(),
                e.regulatoryFeeAmount(),
                e.taxEstimated(),
                e.isFirstPaidOrder(),
                e.isFirstPaidOrderOfAccount(),
                e.buyerPaidOrderCount(),
                e.bizCode());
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

    Browser admin;

    /** 管理员会话（首次登录绑定 TOTP；整个测试类共用一个会话）。 */
    Browser admin() throws Exception {
        if (admin != null) {
            return admin;
        }
        Browser b = new Browser();
        JsonNode first = body(b.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = b.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        admin = b;
        return b;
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

        void setCookie(String name, String value) {
            HttpCookie c = new HttpCookie(name, value);
            c.setPath("/");
            c.setVersion(0);
            cookies.getCookieStore().add(URI.create("http://localhost:" + port + "/"), c);
        }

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
