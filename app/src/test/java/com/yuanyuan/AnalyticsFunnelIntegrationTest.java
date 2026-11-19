package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.analytics.api.AttributionQueryApi;
import com.yuanyuan.analytics.api.TrafficReportApi;
import com.yuanyuan.analytics.application.AnalyticsTestAccess;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.payment.PaySucceeded;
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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 漏斗事件与 PostHog 接入（平台 SPI 计划 K2，设计变更 platform-spi #429–#439），MySQL + Redis，开关 analytics.posthog / attribution / touchpoint 打开，
 * PostHog 接入包从正式产物 zip 加载（target/payment-plugins），分析服务是进程内本地桩 {@link PosthogApiStub}：
 *
 * <ul>
 *   <li>{@code paidOrderEventsReachSink}：已同意分析的访客（带 UTM 触点）登录、加购、进入结算（带地址）、提交、支付 → 转发后桩收到 $identify、
 *       cart_item_added、checkout_started、shipping_info_added、order_submitted（payment_method = card）、order_paid（attributed_source 与归因一致）；
 *       所有事件 JSON 里没有测试买家的邮箱、姓名、电话、街道；
 *   <li>{@code sinkDownDoesNotAffectCheckout}：桩返回 503 → 下单与支付照常，发件箱行 PENDING 且 attempts 递增；桩恢复后下一轮置 SENT；
 *   <li>{@code noConsentNoThirdParty}：未同意分析的买家下单 → 桩收不到他的任何事件，发件箱行 DROPPED；
 *   <li>{@code funnelIsConnected}：后台漏斗经接入包查询，8 步、connected = true，人数来自桩。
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
            "shop.buyer.base-url=https://www.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AnalyticsFunnelIntegrationTest {

    static final long OFFER = 7_421L;
    static final String AID = "k2AnonVisitor-0000000001";
    static final String AID_NO_CONSENT = "k2AnonVisitor-0000000002";
    static final String EMAIL = "K2.Funnel@Example.test";
    static final String BROWSER_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/537.36 Chrome/130.0 Safari/537.36";
    /** 测试买家的个人信息（createAddress 写入的收件人、电话、街道与登录邮箱）：发往分析服务的 JSON 里一律不得出现。 */
    static final List<String> PII = List.of(
            "k2.funnel@example.test", "Ann Buyer", "+15125550100", "5125550100", "512-555-0100", "1 Main St", "78701");

    static final PosthogApiStub STUB = new PosthogApiStub();

    @DynamicPropertySource
    static void posthog(DynamicPropertyRegistry r) {
        r.add("POSTHOG_HOST", STUB::baseUrl);
        r.add("POSTHOG_PROJECT_KEY_REF", () -> "env:K2_TEST_PROJECT_KEY");
        r.add("POSTHOG_PERSONAL_KEY_REF", () -> "env:K2_TEST_PERSONAL_KEY");
        r.add("K2_TEST_PROJECT_KEY", () -> "phc_k2_test_key");
        r.add("K2_TEST_PERSONAL_KEY", () -> "phx_k2_test_key");
        r.add("POSTHOG_PROJECT_ID", () -> "1");
        r.add("POSTHOG_TIMEOUT_MS", () -> "3000");
    }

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
    ApplicationContext ctx;

    @Autowired
    AccountFlowIntegrationTest.CapturingEmailSender mail;

    @Autowired
    TradeTestCatalog.Catalog catalog;

    @Autowired
    DbFeatureFlags featureFlags;

    @Autowired
    ConsentApi consents;

    @Autowired
    AttributionQueryApi attributions;

    @Autowired
    TrafficReportApi reports;

    final JsonMapper json = JsonMapper.builder().build();
    String userId;
    Browser buyer;

    @BeforeAll
    void seed() {
        catalog.put(new TradeTestCatalog.Item(OFFER, 8_421L, 9_421L, "Walnut Serving Tray", "40.00", "Natural"));
        jdbc.sql(
                        "INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed, defective,"
                                + " safety_stock, in_stock, version, created_at, updated_at)"
                                + " VALUES (?, 1, ?, ?, 1, 100, 0, 0, 0, 0, 1, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(OFFER + 50_000, OFFER, OFFER + 1000)
                .update();
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key IN"
                        + " ('analytics.touchpoint', 'analytics.attribution', 'analytics.posthog')")
                .update();
        featureFlags.invalidate();
    }

    @AfterAll
    void stopStub() {
        STUB.close();
    }

    // ---------------------------------------------------------------- 全链路事件到达分析服务

    @Test
    @Order(1)
    void paidOrderEventsReachSink() throws Exception {
        buyer = new Browser();
        buyer.setCookie("yy_aid", AID);
        // 访客在同意层同意分析（PostHog 是第三方，先同意制）
        grantAnalytics(AID);
        touch(AID, "pinterest", "social", "bf2026_tray");
        userId = login(buyer, EMAIL);

        // 登录买家加购 → CartItemAdded → cart_item_added
        HttpResponse<String> added = buyer.send(
                "POST",
                "/api/buyer/v1/cart/items",
                "{\"offerId\":\"" + OFFER + "\",\"quantity\":\"2\"}",
                UUID.randomUUID().toString());
        assertThat(added.statusCode()).as(added.body()).isEqualTo(200);

        String parent = checkoutAndPay(buyer);
        String orderNo = jdbc.sql(
                        "SELECT order_no FROM trade_order WHERE parent_order_no = ? ORDER BY order_no LIMIT 1")
                .param(parent)
                .query(String.class)
                .single();
        await().atMost(Duration.ofSeconds(30))
                .until(() -> !attributions.byOrder(orderNo).isEmpty()
                        && outboxCount("order_paid", orderNo) == 1L
                        && outboxCount("order_submitted", parent) == 1L
                        && count(
                                        "SELECT COUNT(*) FROM ana_event_outbox WHERE name = 'cart_item_added' AND user_id = ?",
                                        Long.parseLong(userId))
                                >= 1L);
        forwardAll();

        String distinct = "u_" + userId;
        assertThat(STUB.events("$identify")).anySatisfy(e -> {
            assertThat(e.path("distinct_id").asString()).isEqualTo(distinct);
            assertThat(e.path("properties").path("$anon_distinct_id").asString())
                    .isEqualTo(AID);
        });
        assertThat(STUB.events("cart_item_added")).anySatisfy(e -> {
            assertThat(e.path("distinct_id").asString()).isEqualTo(distinct);
            assertThat(e.path("properties").path("offer_id").asString()).isEqualTo(String.valueOf(OFFER));
            assertThat(e.path("properties").path("quantity").decimalValue()).isEqualByComparingTo("2");
            assertThat(e.path("properties").path("cart_amount").decimalValue()).isEqualByComparingTo("80.00");
        });
        assertThat(STUB.events("checkout_started")).anySatisfy(e -> {
            assertThat(e.path("properties").path("logged_in").asBoolean()).isTrue();
            assertThat(e.path("properties").path("item_count").decimalValue()).isEqualByComparingTo("1");
        });
        assertThat(STUB.events("shipping_info_added")).anySatisfy(e -> {
            assertThat(e.path("properties").path("state").asString()).isEqualTo("TX");
            assertThat(e.path("properties").has("freight")).isTrue();
            assertThat(e.path("properties").has("tax")).isTrue();
        });
        assertThat(STUB.events("order_submitted")).anySatisfy(e -> {
            assertThat(e.path("properties").path("payment_method").asString()).isEqualTo("card");
            assertThat(e.path("properties").path("amount").decimalValue()).isPositive();
        });
        String attributed = attributions.byOrder(orderNo).stream()
                .filter(a -> a.model().equals("LAST_NON_DIRECT"))
                .findFirst()
                .orElseThrow()
                .source();
        assertThat(attributed).isEqualTo("pinterest");
        assertThat(STUB.events("order_paid")).anySatisfy(e -> {
            assertThat(e.path("properties").path("order_no").asString()).isEqualTo(orderNo);
            assertThat(e.path("properties").path("attributed_source").asString())
                    .isEqualTo(attributed);
            assertThat(e.path("distinct_id").asString()).isEqualTo(distinct);
        });
        // 发往分析服务的 JSON 里没有个人信息
        for (PosthogApiStub.Request r : STUB.requests()) {
            for (String pii : PII) {
                assertThat(r.body().toLowerCase())
                        .as("payload must not contain %s", pii)
                        .doesNotContain(pii.toLowerCase());
            }
        }
        assertThat(count("SELECT COUNT(*) FROM ana_event_outbox WHERE status = 'PENDING'"))
                .isZero();
    }

    // ---------------------------------------------------------------- 分析服务不可用

    @Test
    @Order(2)
    void sinkDownDoesNotAffectCheckout() throws Exception {
        STUB.clear();
        STUB.mode(PosthogApiStub.Mode.DOWN);
        try {
            sinkDown();
        } finally {
            STUB.mode(PosthogApiStub.Mode.OK);
        }
    }

    void sinkDown() throws Exception {
        long started = System.nanoTime();
        String parent = checkoutAndPay(buyer);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(20));
        await().atMost(Duration.ofSeconds(30)).until(() -> outboxCount("order_submitted", parent) == 1L);
        AnalyticsTestAccess.forwardOnce(ctx);
        assertThat(STUB.requests()).isNotEmpty();
        List<Map<String, Object>> rows = jdbc.sql(
                        "SELECT status, attempts FROM ana_event_outbox WHERE name = 'order_submitted' AND biz_no = ?")
                .param(parent)
                .query()
                .listOfRows();
        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.get("status")).isEqualTo("PENDING");
            assertThat(((Number) r.get("attempts")).intValue()).isEqualTo(1);
        });

        STUB.mode(PosthogApiStub.Mode.OK);
        jdbc.sql(
                        "UPDATE ana_event_outbox SET next_attempt_at = UTC_TIMESTAMP(3) - INTERVAL 5 MINUTE WHERE status = 'PENDING'")
                .update();
        forwardAll();
        assertThat(jdbc.sql("SELECT status FROM ana_event_outbox WHERE name = 'order_submitted' AND biz_no = ?")
                        .param(parent)
                        .query(String.class)
                        .single())
                .isEqualTo("SENT");
        assertThat(STUB.events("order_submitted")).isNotEmpty();
    }

    // ---------------------------------------------------------------- 未同意不发第三方

    @Test
    @Order(3)
    void noConsentNoThirdParty() throws Exception {
        STUB.clear();
        Browser other = new Browser();
        other.setCookie("yy_aid", AID_NO_CONSENT);
        String otherId = login(other, "K2.NoConsent@Example.test");
        String parent = checkoutAndPay(other);
        await().atMost(Duration.ofSeconds(30)).until(() -> outboxCount("order_submitted", parent) == 1L);
        forwardAll();
        String distinct = "u_" + otherId;
        assertThat(STUB.events())
                .noneMatch(e -> distinct.equals(e.path("distinct_id").asString())
                        || AID_NO_CONSENT.equals(e.path("distinct_id").asString()));
        assertThat(count(
                        "SELECT COUNT(*) FROM ana_event_outbox WHERE user_id = ? AND status <> 'DROPPED'",
                        Long.parseLong(otherId)))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM ana_event_outbox WHERE user_id = ?", Long.parseLong(otherId)))
                .isPositive();
    }

    // ---------------------------------------------------------------- 后台漏斗

    @Test
    @Order(4)
    void funnelIsConnected() throws Exception {
        // 重新发一次第一位买家的事件到桩（上一用例清空了桩）：直接把 SENT 行改回待发
        jdbc.sql(
                        "UPDATE ana_event_outbox SET status = 'PENDING', next_attempt_at = UTC_TIMESTAMP(3) - INTERVAL 5 MINUTE WHERE user_id = ?"
                                + " AND status = 'SENT'")
                .param(Long.parseLong(userId))
                .update();
        forwardAll();
        LocalDate today = LocalDate.now(ZoneId.of("America/Los_Angeles"));
        TrafficReportApi.FunnelView f = reports.funnel(today.minusDays(1), today.plusDays(1));
        assertThat(f.connected()).isTrue();
        assertThat(f.steps())
                .extracting(TrafficReportApi.FunnelStep::step)
                .containsExactly(
                        "session_started",
                        "product_viewed",
                        "cart_item_added",
                        "checkout_started",
                        "shipping_info_added",
                        "order_submitted",
                        "order_paid",
                        "order_shipped");
        assertThat(f.steps().get(6).count()).isEqualTo(1L);
        assertThat(STUB.requests()).anyMatch(r -> r.path().equals("/api/projects/1/query/"));
    }

    // ---------------------------------------------------------------- 工具

    /** 结算（立即购买 + 地址）→ 提交（卡）→ 支付成功事件；返回父单号。 */
    String checkoutAndPay(Browser b) throws Exception {
        String address = createAddress(b);
        HttpResponse<String> created = b.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + OFFER
                        + "\",\"quantity\":\"1\"}],\"addressId\":\"" + address + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        JsonNode page = body(created);
        HttpResponse<String> submitted = b.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                TradeFlowIntegrationTest.submitBody(
                        page.get("version").asLong(),
                        TradeFlowIntegrationTest.submitToken(page),
                        TradeFlowIntegrationTest.payOf(page),
                        "tok_success"));
        assertThat(submitted.statusCode()).as(submitted.body()).isEqualTo(200);
        String parent = body(submitted).get("parentOrderNo").asString();
        publishPaid(parent);
        return parent;
    }

    void forwardAll() {
        for (int i = 0; i < 10 && AnalyticsTestAccess.forwardOnce(ctx) > 0; i++) {
            // 逐批
        }
    }

    long outboxCount(String name, String bizNo) {
        return count("SELECT COUNT(*) FROM ana_event_outbox WHERE name = ? AND biz_no = ?", name, bizNo);
    }

    void grantAnalytics(String anonId) {
        consents.record(new ConsentApi.RecordConsentCommand(
                null,
                ConsentApi.SUBJECT_VISITOR,
                anonId,
                ConsentPurpose.ANALYTICS,
                ConsentStatus.GRANTED,
                ConsentSource.BANNER,
                "cookie-v1",
                null,
                null));
    }

    void touch(String anonId, String source, String medium, String campaign) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("anonId", anonId);
        body.put("utmSource", source);
        body.put("utmMedium", medium);
        body.put("utmCampaign", campaign);
        body.put("landingType", "PRODUCT");
        body.put("occurredAt", Instant.now().toString());
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/analytics/touchpoints"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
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
