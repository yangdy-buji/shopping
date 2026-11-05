package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.config.SysConfig;
import java.lang.reflect.Method;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 波次 3 切片 U1 买家资产（真实 HTTP + Cookie，MySQL + Redis，商品、价格、库存都是真实实现，邮件用捕获替身）：
 * 收藏与失效标灰、最近浏览（同意、合并、清空）、到货通知（真实库存调整触发 StockChanged、按订阅顺序分批、售罄停止、再到货、重新订阅发第二封、
 * 未同意营销也能收到、退订、撤回营销同意取消等待、发送页脚与一键退订头）、订阅人数、隐私导出与删除、留存清理。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0", "shop.messaging.routes.email=capture"})
@ActiveProfiles({"web", "test"})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BuyerAssetIntegrationTest {

    static final String BACK = "is back in stock";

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
        CapturingEmail capturingEmail() {
            return new CapturingEmail();
        }
    }

    static class CapturingEmail implements ChannelProvider {
        final List<OutboundMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public MessageChannel channel() {
            return MessageChannel.EMAIL;
        }

        @Override
        public String code() {
            return "capture";
        }

        @Override
        public Capabilities capabilities() {
            return new Capabilities(true, true);
        }

        @Override
        public SendReceipt send(OutboundMessage message) {
            sent.add(message);
            return new SendReceipt(MessageChannel.EMAIL, "test", "<" + sent.size() + "@test>");
        }

        List<OutboundMessage> to(String to, String subjectPart) {
            return sent.stream()
                    .filter(m -> m.to().equals(to) && m.subject().contains(subjectPart))
                    .toList();
        }

        OutboundMessage lastOtp(String to) {
            return sent.stream()
                    .filter(m -> m.to().equals(to) && m.subject().contains("verification code"))
                    .reduce((a, b) -> b)
                    .orElseThrow();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    CapturingEmail mail;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext context;

    final JsonMapper json = JsonMapper.builder().build();
    static Browser admin;
    static String leaf;
    static String brand;
    static String colorAttr;
    static String blackValue;
    static int counter;

    /** 上架且有货的一个商品。 */
    record Item(String family, String productId, String offerId, String warehouseId, String title) {}

    record Buyer(long id, String email, Browser browser) {}

    // ---------------------------------------------------------------- 收藏

    @Test
    @Order(1)
    void favoritesListLatestFirstAndGreyOutUnavailableItems() throws Exception {
        Item a = item();
        Item b = item();
        Buyer buyer = register(false);
        assertThat(new Browser()
                        .send("PUT", "/api/buyer/v1/account/favorites/" + a.productId, null)
                        .statusCode())
                .as("游客不能收藏")
                .isEqualTo(401);
        assertThat(buyer.browser
                        .send("PUT", "/api/buyer/v1/account/favorites/999999999", null)
                        .statusCode())
                .as("不存在的商品")
                .isEqualTo(404);
        put(buyer, "/api/buyer/v1/account/favorites/" + a.productId);
        put(buyer, "/api/buyer/v1/account/favorites/" + a.productId); // 重复无害
        Thread.sleep(5);
        put(buyer, "/api/buyer/v1/account/favorites/" + b.productId);

        JsonNode page = buyer.browser.getJson("/api/buyer/v1/account/favorites");
        assertThat(page.get("total").asLong()).isEqualTo(2);
        assertThat(page.get("items").get(0).get("product").get("productId").asString())
                .isEqualTo(b.productId);
        JsonNode card = page.get("items").get(1).get("product");
        assertThat(card.get("available").asBoolean()).isTrue();
        assertThat(card.get("price").get("amount").asString()).isEqualTo("50.00");
        assertThat(card.get("url").asString()).contains("?v=" + a.productId);

        // 详情页按钮状态
        JsonNode state = buyer.browser.getJson(
                "/api/buyer/v1/account/product-asset-state?productId=" + a.productId + "&offerId=" + a.offerId);
        assertThat(state.get("favorited").asBoolean()).isTrue();
        assertThat(state.get("stockAlertWaiting").asBoolean()).isFalse();

        // 下架：标灰而不是消失
        admin.ok("POST", "/api/admin/v1/offers/off-shelf", Map.of("offerIds", List.of(a.offerId)));
        JsonNode after = buyer.browser.getJson("/api/buyer/v1/account/favorites");
        assertThat(after.get("items").get(1).get("product").get("available").asBoolean())
                .isFalse();

        // 取消（重复无害）；别人的收藏不受影响
        Buyer other = register(false);
        put(other, "/api/buyer/v1/account/favorites/" + b.productId);
        assertThat(buyer.browser
                        .send("DELETE", "/api/buyer/v1/account/favorites/" + b.productId, null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(buyer.browser
                        .send("DELETE", "/api/buyer/v1/account/favorites/" + b.productId, null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(buyer.browser
                        .getJson("/api/buyer/v1/account/favorites")
                        .get("total")
                        .asLong())
                .isEqualTo(1);
        assertThat(other.browser
                        .getJson("/api/buyer/v1/account/favorites")
                        .get("total")
                        .asLong())
                .isEqualTo(1);

        // 上限：第 1001 件被拒
        jdbc.sql("""
                        INSERT INTO favorite (buyer_id, product_id, created_at)
                        WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 1000)
                        SELECT ?, 500000000 + i, UTC_TIMESTAMP(3) FROM n""").param(other.id).update();
        HttpResponse<String> over = other.browser.send("PUT", "/api/buyer/v1/account/favorites/" + a.productId, null);
        assertThat(over.statusCode()).isEqualTo(422);
        assertThat(json.readTree(over.body()).get("code").asString()).isEqualTo("USER_FAVORITE_LIMIT");
    }

    // ---------------------------------------------------------------- 最近浏览

    @Test
    @Order(2)
    void recentViewsRespectConsentMergeAndClear() throws Exception {
        Item a = item();
        Item b = item();
        Buyer buyer = register(false);
        postOk(buyer, "/api/buyer/v1/account/recent-views", "{\"productId\":\"" + a.productId + "\"}");
        Thread.sleep(5);
        JsonNode rec = json.readTree(
                postOk(buyer, "/api/buyer/v1/account/recent-views", "{\"productId\":\"" + b.productId + "\"}"));
        assertThat(rec.get("recorded").asBoolean()).as("未决定视为未拒绝").isTrue();
        // 重复浏览只更新时间
        Thread.sleep(5);
        postOk(buyer, "/api/buyer/v1/account/recent-views", "{\"productId\":\"" + a.productId + "\"}");
        JsonNode list =
                buyer.browser.getJson("/api/buyer/v1/account/recent-views").get("items");
        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("product").get("productId").asString()).isEqualTo(a.productId);

        // 合并：取较新的时间、未来时间按现在、90 天前丢弃、已有记录不被旧时间覆盖
        Item c = item();
        Item d = item();
        String merged = postOk(
                buyer,
                "/api/buyer/v1/account/recent-views/merge",
                "{\"items\":["
                        + "{\"productId\":\"" + a.productId + "\",\"viewedAt\":\"2026-01-01T00:00:00Z\"},"
                        + "{\"productId\":\"" + c.productId + "\",\"viewedAt\":\""
                        + Instant.now().plus(Duration.ofDays(3)) + "\"},"
                        + "{\"productId\":\"" + d.productId + "\",\"viewedAt\":\""
                        + Instant.now().minus(Duration.ofDays(91)) + "\"}]}");
        assertThat(json.readTree(merged).get("merged").asInt()).isLessThanOrEqualTo(2);
        JsonNode afterMerge =
                buyer.browser.getJson("/api/buyer/v1/account/recent-views").get("items");
        List<String> ids = new ArrayList<>();
        afterMerge.forEach(n -> ids.add(n.get("product").get("productId").asString()));
        assertThat(ids).startsWith(c.productId, a.productId).doesNotContain(d.productId);
        assertThat(jdbc.sql(
                                // 传入的是 3 天后；留 1 分钟余量：viewed_at 用应用时钟，比较用容器时钟，两者可有偏差
                                "SELECT viewed_at <= UTC_TIMESTAMP(3) + INTERVAL 1 MINUTE FROM browse_history"
                                        + " WHERE buyer_id = ? AND product_id = ?")
                        .params(buyer.id, Long.parseLong(c.productId))
                        .query(Integer.class)
                        .single())
                .as("未来时间按现在")
                .isEqualTo(1);

        // 合并截到 200 条
        jdbc.sql("""
                        INSERT INTO browse_history (buyer_id, product_id, viewed_at)
                        WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 205)
                        SELECT ?, 600000000 + i, UTC_TIMESTAMP(3) - INTERVAL i MINUTE FROM n""").param(buyer.id).update();
        postOk(buyer, "/api/buyer/v1/account/recent-views/merge", "{\"items\":[]}");
        assertThat(viewCount(buyer.id)).isEqualTo(200);

        // 拒绝分析类同意 → 立即清空，之后不再记录（含合并）
        HttpResponse<String> consent = buyer.browser.send(
                "POST",
                "/api/buyer/v1/privacy/consents",
                "{\"visitorId\":\"visitor-" + UUID.randomUUID().toString().substring(0, 8)
                        + "\",\"analytics\":false,\"advertising\":false,\"textVersion\":\"cookie-v1\"}");
        assertThat(consent.statusCode()).as(consent.body()).isEqualTo(200);
        assertThat(viewCount(buyer.id)).isZero();
        JsonNode denied = json.readTree(
                postOk(buyer, "/api/buyer/v1/account/recent-views", "{\"productId\":\"" + a.productId + "\"}"));
        assertThat(denied.get("recorded").asBoolean()).isFalse();
        postOk(
                buyer,
                "/api/buyer/v1/account/recent-views/merge",
                "{\"items\":[{\"productId\":\"" + a.productId + "\",\"viewedAt\":\"" + Instant.now() + "\"}]}");
        assertThat(viewCount(buyer.id)).isZero();

        // 买家主动清空
        Buyer other = register(false);
        postOk(other, "/api/buyer/v1/account/recent-views", "{\"productId\":\"" + a.productId + "\"}");
        assertThat(other.browser
                        .send("DELETE", "/api/buyer/v1/account/recent-views", null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(viewCount(other.id)).isZero();

        // 公开卡片接口（游客的本地记录用）：顺序与入参一致，不下发 XSRF，超限 400
        Browser guest = new Browser();
        HttpResponse<String> cards = guest.send(
                "GET",
                "/api/buyer/v1/catalog/product-cards?productIds=" + b.productId + "," + c.productId + ",999",
                null);
        assertThat(cards.statusCode()).as(cards.body()).isEqualTo(200);
        assertThat(guest.xsrf()).isNull();
        JsonNode cardItems = json.readTree(cards.body()).get("items");
        assertThat(cardItems).hasSize(2);
        assertThat(cardItems.get(0).get("productId").asString()).isEqualTo(b.productId);
        assertThat(guest.send("GET", "/api/buyer/v1/catalog/product-cards?productIds=abc", null)
                        .statusCode())
                .isEqualTo(400);

        // 草稿与封禁：记录不校验商品，但读不到未发布的内容；封禁的对游客等同不存在，账号里标灰且没有链接
        Item hidden = item();
        Buyer curious = register(false);
        postOk(curious, "/api/buyer/v1/account/recent-views", "{\"productId\":\"" + hidden.productId + "\"}");
        setProductStatus(hidden, "DRAFT");
        assertThat(curious.browser.getJson("/api/buyer/v1/account/recent-views").get("items"))
                .isEmpty();
        assertThat(json.readTree(guest.send(
                                        "GET",
                                        "/api/buyer/v1/catalog/product-cards?productIds=" + hidden.productId,
                                        null)
                                .body())
                        .get("items"))
                .isEmpty();
        setProductStatus(hidden, "BLOCKED");
        assertThat(json.readTree(guest.send(
                                        "GET",
                                        "/api/buyer/v1/catalog/product-cards?productIds=" + hidden.productId,
                                        null)
                                .body())
                        .get("items"))
                .isEmpty();
        JsonNode blocked = curious.browser
                .getJson("/api/buyer/v1/account/recent-views")
                .get("items")
                .get(0)
                .get("product");
        assertThat(blocked.get("available").asBoolean()).isFalse();
        assertThat(blocked.get("url").isNull()).isTrue();
    }

    // ---------------------------------------------------------------- 到货通知

    @Test
    @Order(3)
    void restockNotifiesInSubscriptionOrderBatchByBatchAndStopsWhenSoldOut() throws Exception {
        Item it = item();
        Buyer early = register(false); // 未同意营销：这次订阅就是依据
        Buyer middle = register(true);
        Buyer late = register(false);
        String subscribe = "{\"productId\":\"" + it.productId + "\",\"offerId\":\"" + it.offerId + "\"}";

        // 有货不能订阅
        HttpResponse<String> inStock = early.browser.send("POST", "/api/buyer/v1/account/stock-alerts", subscribe);
        assertThat(inStock.statusCode()).as(inStock.body()).isEqualTo(422);
        assertThat(json.readTree(inStock.body()).get("code").asString()).isEqualTo("USER_STOCK_ALERT_NOT_AVAILABLE");

        // 售罄（StockChanged inStock = false），依次订阅
        setStock(it, "0");
        awaitInStock(it, false);
        for (Buyer b : List.of(early, middle, late)) {
            postOk(b, "/api/buyer/v1/account/stock-alerts", subscribe);
            Thread.sleep(5);
        }
        String firstTime = alertColumn(early.id, it, "subscribed_at");
        Thread.sleep(5);
        postOk(early, "/api/buyer/v1/account/stock-alerts", subscribe);
        assertThat(alertColumn(early.id, it, "subscribed_at")).as("重复订阅不改变排队位置").isEqualTo(firstTime);
        JsonNode state = early.browser.getJson(
                "/api/buyer/v1/account/product-asset-state?productId=" + it.productId + "&offerId=" + it.offerId);
        assertThat(state.get("stockAlertWaiting").asBoolean()).isTrue();
        assertThat(admin.subscribers(it.offerId)).as("后台订阅人数").isEqualTo(3);

        // 补货：每批 1 个，第一批由事件立即发给最早订阅的买家
        setConfig("user.stock-alert.batch-size", "1");
        try {
            setStock(it, "1");
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(mail.to(early.email, BACK)).hasSize(1));
            assertThat(alertColumn(early.id, it, "status")).isEqualTo("NOTIFIED");
            assertThat(alertColumn(middle.id, it, "status")).isEqualTo("WAITING");
            assertThat(admin.subscribers(it.offerId)).isEqualTo(2);

            OutboundMessage m = mail.to(early.email, BACK).getFirst();
            assertThat(m.subject()).startsWith(it.title);
            assertThat(m.promotional()).as("营销邮件形式").isTrue();
            assertThat(m.textBody())
                    .contains(it.title)
                    .contains("?v=" + it.productId + "&utm_source=email")
                    .contains("promotional email")
                    .contains("asked us to tell you")
                    .contains("/unsubscribe?token=")
                    .doesNotContain("opted in to marketing");
            assertThat(m.headers().get("List-Unsubscribe-Post")).isEqualTo("List-Unsubscribe=One-Click");

            // 站内信
            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(early.browser
                                    .getJson("/api/buyer/v1/inbox")
                                    .get("items")
                                    .get(0)
                                    .get("title")
                                    .asString())
                            .isEqualTo("Back in stock"));

            // 任务推进第二批
            assertThat(advanceAll()).isEqualTo(1);
            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(mail.to(middle.email, BACK)).hasSize(1));
            assertThat(alertColumn(late.id, it, "status")).isEqualTo("WAITING");

            // 售罄：停止，剩下的继续等；任务不再发
            setStock(it, "0");
            awaitInStock(it, false);
            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(waveInStock(it)).isZero());
            assertThat(advanceAll()).isZero();
            assertThat(alertColumn(late.id, it, "status")).isEqualTo("WAITING");
            assertThat(mail.to(late.email, BACK)).isEmpty();

            // 乱序：比最新事件更早的“有货”事件不生效
            jdbc.sql("UPDATE stock_alert_wave SET last_event_at = UTC_TIMESTAMP(3) + INTERVAL 1 DAY WHERE offer_id = ?")
                    .param(Long.parseLong(it.offerId))
                    .update();
            setStock(it, "1");
            awaitInStock(it, true);
            Thread.sleep(1000);
            assertThat(waveInStock(it)).as("迟到事件不改变状态").isZero();
            jdbc.sql("UPDATE stock_alert_wave SET last_event_at = UTC_TIMESTAMP(3) - INTERVAL 1 DAY WHERE offer_id = ?")
                    .param(Long.parseLong(it.offerId))
                    .update();
            setStock(it, "0");
            awaitInStock(it, false);

            // 再到货：轮到最后一位；再一轮后游标收口
            setStock(it, "1");
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(mail.to(late.email, BACK)).hasSize(1));
            advanceAll();
            assertThat(jdbc.sql("SELECT pending FROM stock_alert_wave WHERE offer_id = ?")
                            .param(Long.parseLong(it.offerId))
                            .query(Integer.class)
                            .single())
                    .isZero();

            // 一次订阅只通知一次：再次到货不重发；重新订阅（复用同一行）后能收第二封
            setStock(it, "0");
            awaitInStock(it, false);
            setStock(it, "1");
            awaitInStock(it, true);
            Thread.sleep(1000);
            assertThat(mail.to(early.email, BACK)).hasSize(1);
            setStock(it, "0");
            awaitInStock(it, false);
            postOk(early, "/api/buyer/v1/account/stock-alerts", subscribe);
            assertThat(alertColumn(early.id, it, "status")).isEqualTo("WAITING");
            assertThat(alertColumn(early.id, it, "notified_at")).isNull();
            setStock(it, "1");
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(mail.to(early.email, BACK)).hasSize(2));
        } finally {
            setConfig("user.stock-alert.batch-size", "50");
        }
    }

    @Test
    @Order(4)
    void offShelfItemsWaitUntilRelistedAndListsShowAlerts() throws Exception {
        Item it = item();
        Buyer buyer = register(false);
        setStock(it, "0");
        awaitInStock(it, false);
        postOk(
                buyer,
                "/api/buyer/v1/account/stock-alerts",
                "{\"productId\":\"" + it.productId + "\",\"offerId\":\"" + it.offerId + "\"}");
        JsonNode list = buyer.browser.getJson("/api/buyer/v1/account/stock-alerts");
        assertThat(list.get("total").asLong()).isEqualTo(1);
        assertThat(list.get("items").get(0).get("status").asString()).isEqualTo("WAITING");
        assertThat(list.get("items").get(0).get("product").get("outOfStock").asBoolean())
                .isTrue();

        // 补货时已下架：不发，买家不会点到买不了的商品；重新上架后任务继续
        admin.ok("POST", "/api/admin/v1/offers/off-shelf", Map.of("offerIds", List.of(it.offerId)));
        setStock(it, "1");
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(waveInStock(it)).isEqualTo(1));
        Thread.sleep(500);
        assertThat(mail.to(buyer.email, BACK)).isEmpty();
        assertThat(alertColumn(buyer.id, it, "status")).isEqualTo("WAITING");
        admin.ok("POST", "/api/admin/v1/offers/on-shelf", Map.of("offerIds", List.of(it.offerId)));
        assertThat(advanceAll()).isGreaterThanOrEqualTo(1);
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.to(buyer.email, BACK)).hasSize(1));

        // 取消后不再通知
        Item other = item();
        setStock(other, "0");
        awaitInStock(other, false);
        postOk(
                buyer,
                "/api/buyer/v1/account/stock-alerts",
                "{\"productId\":\"" + other.productId + "\",\"offerId\":\"" + other.offerId + "\"}");
        assertThat(buyer.browser
                        .send("DELETE", "/api/buyer/v1/account/stock-alerts/" + other.offerId, null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(alertColumn(buyer.id, other, "status")).isEqualTo("CANCELLED");
        setStock(other, "1");
        awaitInStock(other, true);
        Thread.sleep(500);
        assertThat(mail.sent.stream()
                        .filter(m -> m.to().equals(buyer.email) && m.subject().startsWith(other.title)))
                .isEmpty();

        // 长期下架且订阅都已过期：游标收口，不再占扫描名额
        Item gone = item();
        setStock(gone, "0");
        awaitInStock(gone, false);
        postOk(
                buyer,
                "/api/buyer/v1/account/stock-alerts",
                "{\"productId\":\"" + gone.productId + "\",\"offerId\":\"" + gone.offerId + "\"}");
        admin.ok("POST", "/api/admin/v1/offers/off-shelf", Map.of("offerIds", List.of(gone.offerId)));
        setStock(gone, "1");
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(waveInStock(gone)).isEqualTo(1));
        jdbc.sql("UPDATE stock_alert SET expires_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE offer_id = ?")
                .param(Long.parseLong(gone.offerId))
                .update();
        advanceAll();
        assertThat(jdbc.sql("SELECT pending FROM stock_alert_wave WHERE offer_id = ?")
                        .param(Long.parseLong(gone.offerId))
                        .query(Integer.class)
                        .single())
                .isZero();

        // 等待上限：第 201 个被拒（已在等待的重复订阅不受影响）
        Item third = item();
        setStock(third, "0");
        awaitInStock(third, false);
        Buyer heavy = register(false);
        jdbc.sql("""
                        INSERT INTO stock_alert (id, buyer_id, offer_id, product_id, status, subscribed_at, expires_at)
                        WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 200)
                        SELECT ? + i, ?, 800000000 + i, 1, 'WAITING', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3) + INTERVAL 90 DAY FROM n""").params(heavy.id, heavy.id).update();
        HttpResponse<String> tooMany = heavy.browser.send(
                "POST",
                "/api/buyer/v1/account/stock-alerts",
                "{\"productId\":\"" + third.productId + "\",\"offerId\":\"" + third.offerId + "\"}");
        assertThat(tooMany.statusCode()).isEqualTo(422);
        assertThat(json.readTree(tooMany.body()).get("code").asString()).isEqualTo("USER_STOCK_ALERT_LIMIT");

        // 虚拟商品或不存在的商品不能订阅
        assertThat(buyer.browser
                        .send(
                                "POST",
                                "/api/buyer/v1/account/stock-alerts",
                                "{\"productId\":\"999999999\",\"offerId\":\"1\"}")
                        .statusCode())
                .isEqualTo(404);
    }

    @Test
    @Order(5)
    void unsubscribingStopsAlertsAndANewSubscriptionIsTheOnlyWayBack() throws Exception {
        Item a = item();
        Item b = item();
        setStock(a, "0");
        setStock(b, "0");
        awaitInStock(a, false);
        awaitInStock(b, false);
        Buyer buyer = register(false);
        postOk(
                buyer,
                "/api/buyer/v1/account/stock-alerts",
                "{\"productId\":\"" + a.productId + "\",\"offerId\":\"" + a.offerId + "\"}");
        setStock(a, "1");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mail.to(buyer.email, BACK)).hasSize(1));

        // 邮件的一键退订：无 Cookie、无 CSRF；只退到货通知
        Matcher token = Pattern.compile("token=([^>&\\s]+)")
                .matcher(mail.to(buyer.email, BACK).getFirst().headers().get("List-Unsubscribe"));
        assertThat(token.find()).isTrue();
        HttpResponse<String> unsub = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/notifications/unsubscribe?token=" + token.group(1)))
                                .header("Content-Type", "application/x-www-form-urlencoded")
                                .POST(HttpRequest.BodyPublishers.ofString("List-Unsubscribe=One-Click"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(unsub.statusCode()).as(unsub.body()).isEqualTo(200);
        assertThat(json.readTree(unsub.body()).get("topic").asString()).isEqualTo("BACK_IN_STOCK_EMAIL");
        assertThat(pref(buyer, "BACK_IN_STOCK_EMAIL")).isFalse();
        assertThat(buyer.browser
                        .getJson("/api/buyer/v1/account/product-asset-state?productId=" + b.productId + "&offerId="
                                + b.offerId)
                        .get("stockAlertWaiting")
                        .asBoolean())
                .isFalse();

        // 退订前的等待行：列表如实显示取消；补货时转 CANCELLED、不发
        jdbc.sql("""
                        INSERT INTO stock_alert (id, buyer_id, offer_id, product_id, channel, status, subscribed_at, expires_at, version)
                        VALUES (?, ?, ?, ?, 'EMAIL', 'WAITING', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3) + INTERVAL 90 DAY, 0)""")
                .params(
                        UUID.randomUUID().getMostSignificantBits() >>> 1,
                        buyer.id,
                        Long.parseLong(b.offerId),
                        Long.parseLong(b.productId))
                .update();
        assertThat(buyer.browser
                        .getJson("/api/buyer/v1/account/stock-alerts")
                        .get("items")
                        .get(0)
                        .get("status")
                        .asString())
                .isEqualTo("CANCELLED");
        setStock(b, "1");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(alertColumn(buyer.id, b, "status")).isEqualTo("CANCELLED"));
        assertThat(mail.to(buyer.email, BACK)).hasSize(1);

        // 之后再次明确订阅：偏好重新打开（只这一件），能收到
        setStock(a, "0");
        awaitInStock(a, false);
        postOk(
                buyer,
                "/api/buyer/v1/account/stock-alerts",
                "{\"productId\":\"" + a.productId + "\",\"offerId\":\"" + a.offerId + "\"}");
        assertThat(pref(buyer, "BACK_IN_STOCK_EMAIL")).isTrue();
        setStock(a, "1");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mail.to(buyer.email, BACK)).hasSize(2));

        // 撤回营销同意：取消当时等待的订阅（CAN-SPAM 退订后不再发）；之后的订阅仍然有效
        Buyer marketer = register(true);
        Item c = item();
        setStock(c, "0");
        awaitInStock(c, false);
        String sub = "{\"productId\":\"" + c.productId + "\",\"offerId\":\"" + c.offerId + "\"}";
        postOk(marketer, "/api/buyer/v1/account/stock-alerts", sub);
        HttpResponse<String> off = marketer.browser.send(
                "PUT", "/api/buyer/v1/account/notification-preferences/MARKETING_EMAIL", "{\"optedIn\":false}");
        assertThat(off.statusCode()).as(off.body()).isEqualTo(200);
        assertThat(alertColumn(marketer.id, c, "status")).isEqualTo("CANCELLED");
        postOk(marketer, "/api/buyer/v1/account/stock-alerts", sub);
        setStock(c, "1");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mail.to(marketer.email, BACK)).hasSize(1));
    }

    // ---------------------------------------------------------------- 隐私与留存

    @Test
    @Order(6)
    void privacyExportAndDeleteCoverBuyerAssets() throws Exception {
        Item a = item();
        setStock(a, "0");
        awaitInStock(a, false);
        Buyer buyer = register(false);
        put(buyer, "/api/buyer/v1/account/favorites/" + a.productId);
        postOk(buyer, "/api/buyer/v1/account/recent-views", "{\"productId\":\"" + a.productId + "\"}");
        postOk(
                buyer,
                "/api/buyer/v1/account/stock-alerts",
                "{\"productId\":\"" + a.productId + "\",\"offerId\":\"" + a.offerId + "\"}");

        JsonNode req = json.readTree(postOk(
                buyer,
                "/api/buyer/v1/privacy/requests",
                "{\"requestId\":\"assets-acc-" + buyer.id + "\",\"type\":\"ACCESS\"}"));
        String no = req.get("requestNo").asString();
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(buyer.browser
                                .send("GET", "/api/buyer/v1/privacy/requests/" + no + "/export", null)
                                .statusCode())
                        .isEqualTo(200));
        JsonNode export = json.readTree(buyer.browser
                .send("GET", "/api/buyer/v1/privacy/requests/" + no + "/export", null)
                .body());
        assertThat(export.get("favorites").get(0).get("product").asString()).isEqualTo(a.title);
        assertThat(export.get("recentlyViewed").get(0).get("productId").asString())
                .isEqualTo(a.productId);
        assertThat(export.get("stockAlerts").get(0).get("status").asString()).isEqualTo("WAITING");

        postOk(
                buyer,
                "/api/buyer/v1/account/close",
                "{\"requestId\":\"assets-close-" + buyer.id + "\",\"confirm\":true}");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(rows("favorite", buyer.id)).isZero();
            assertThat(rows("browse_history", buyer.id)).isZero();
            assertThat(rows("stock_alert", buyer.id)).isZero();
        });
    }

    @Test
    @Order(7)
    void retentionPurgesOldViewsAndEndedAlertsButSkipsLegalHolds() throws Exception {
        long free = 940_001L;
        long held = 940_002L;
        jdbc.sql("""
                        INSERT INTO legal_hold (id, hold_no, scope_type, scope_id, reason, created_by, created_at)
                        VALUES (940002, 'LH-U1', 'USER', ?, 'Audit', 1, UTC_TIMESTAMP(3))""").param(String.valueOf(held)).update();
        for (long b : List.of(free, held)) {
            jdbc.sql("INSERT INTO browse_history VALUES (?, 1, UTC_TIMESTAMP(3) - INTERVAL 91 DAY)")
                    .param(b)
                    .update();
            jdbc.sql("INSERT INTO browse_history VALUES (?, 2, UTC_TIMESTAMP(3) - INTERVAL 1 DAY)")
                    .param(b)
                    .update();
            jdbc.sql("""
                            INSERT INTO stock_alert (id, buyer_id, offer_id, product_id, status, subscribed_at, expires_at)
                            VALUES (?, ?, 1, 1, 'NOTIFIED', UTC_TIMESTAMP(3) - INTERVAL 400 DAY, UTC_TIMESTAMP(3) - INTERVAL 310 DAY)""").params(b, b).update();
            jdbc.sql("""
                            INSERT INTO stock_alert (id, buyer_id, offer_id, product_id, status, subscribed_at, expires_at)
                            VALUES (?, ?, 2, 1, 'WAITING', UTC_TIMESTAMP(3) - INTERVAL 91 DAY, UTC_TIMESTAMP(3) - INTERVAL 1 DAY)""").params(b + 10_000, b).update();
        }
        // 超过 200 条：只留最新的 200 条
        jdbc.sql("""
                        INSERT INTO browse_history (buyer_id, product_id, viewed_at)
                        WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 250)
                        SELECT 940003, 700000000 + i, UTC_TIMESTAMP(3) - INTERVAL i MINUTE FROM n""").update();
        // 不再使用的游标
        jdbc.sql("""
                        INSERT INTO stock_alert_wave (offer_id, product_id, in_stock, pending, last_event_at, updated_at)
                        VALUES (940009, 1, 1, 0, UTC_TIMESTAMP(3) - INTERVAL 100 DAY, UTC_TIMESTAMP(3) - INTERVAL 100 DAY)""").update();

        Object job = context.getAutowireCapableBeanFactory()
                .createBean(Class.forName("com.yuanyuan.user.application.BuyerAssetJobs"));
        Method purge = job.getClass().getDeclaredMethod("purgeAsOf", Instant.class);
        purge.setAccessible(true);
        purge.invoke(job, Instant.now());

        assertThat(viewCount(free)).isEqualTo(1);
        assertThat(viewCount(held)).as("法律保留跳过").isEqualTo(2);
        assertThat(viewCount(940_003L)).isEqualTo(200);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM browse_history WHERE buyer_id = 940003 AND product_id = 700000250")
                        .query(Integer.class)
                        .single())
                .as("最旧的被裁掉")
                .isZero();
        assertThat(rows("stock_alert", free)).as("满 1 年的结束行删除，过期的留下").isEqualTo(1);
        assertThat(rows("stock_alert", held)).isEqualTo(2);
        assertThat(jdbc.sql("SELECT status FROM stock_alert WHERE id = ?")
                        .param(free + 10_000)
                        .query(String.class)
                        .single())
                .as("过期转 EXPIRED")
                .isEqualTo("EXPIRED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM stock_alert_wave WHERE offer_id = 940009")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    // ---------------------------------------------------------------- helpers

    int advanceAll() throws Exception {
        Object d = context.getBean(Class.forName("com.yuanyuan.user.application.StockAlertDispatcher"));
        Method m = org.springframework.aop.support.AopUtils.getTargetClass(d).getDeclaredMethod("advanceAll");
        m.setAccessible(true);
        return (int) m.invoke(d);
    }

    int viewCount(long buyerId) {
        return rows("browse_history", buyerId);
    }

    int rows(String table, long buyerId) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table + " WHERE buyer_id = ?")
                .param(buyerId)
                .query(Integer.class)
                .single();
    }

    String alertColumn(long buyerId, Item it, String column) {
        return jdbc.sql("SELECT " + column + " FROM stock_alert WHERE buyer_id = ? AND offer_id = ?")
                .params(buyerId, Long.parseLong(it.offerId))
                .query((rs, i) -> Optional.ofNullable(rs.getString(1)))
                .single()
                .orElse(null);
    }

    int waveInStock(Item it) {
        return jdbc.sql("SELECT in_stock FROM stock_alert_wave WHERE offer_id = ?")
                .param(Long.parseLong(it.offerId))
                .query(Integer.class)
                .optional()
                .orElse(-1);
    }

    boolean pref(Buyer b, String key) throws Exception {
        for (JsonNode n : b.browser
                .getJson("/api/buyer/v1/account/notification-preferences")
                .get("items")) {
            if (key.equals(n.get("key").asString())) {
                return n.get("optedIn").asBoolean();
            }
        }
        throw new AssertionError("no item " + key);
    }

    void put(Buyer b, String path) throws Exception {
        HttpResponse<String> r = b.browser.send("PUT", path, null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    }

    String postOk(Buyer b, String path, String body) throws Exception {
        HttpResponse<String> r = b.browser.send("POST", path, body);
        assertThat(r.statusCode()).as(path + " " + r.body()).isEqualTo(200);
        return r.body();
    }

    void setProductStatus(Item it, String status) {
        jdbc.sql("UPDATE product SET status = ? WHERE id = ?")
                .params(status, Long.parseLong(it.productId))
                .update();
    }

    void setConfig(String key, String value) throws Exception {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        SysConfig c = context.getBean(SysConfig.class);
        c.getClass().getMethod("invalidate").invoke(c);
    }

    /** 盘点到指定可售数（真实库存路径，切换时发 StockChanged）。 */
    void setStock(Item it, String quantity) throws Exception {
        String no = admin.ok(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId",
                                UUID.randomUUID().toString(),
                                "warehouseId",
                                it.warehouseId,
                                "type",
                                "STOCKTAKE",
                                "lines",
                                List.of(Map.of("offerId", it.offerId, "quantity", quantity))))
                .get("adjustmentNo")
                .asString();
        admin.ok("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
    }

    void awaitInStock(Item it, boolean inStock) {
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(
                                admin.stockRow(it.offerId).get("inStock").asBoolean())
                        .isEqualTo(inStock));
    }

    /** 建一个上架、有货、$50 的商品（完整走后台接口）。 */
    Item item() throws Exception {
        if (admin == null) {
            admin = new Browser();
            admin.loginAdmin();
            colorAttr = admin.ok(
                            "POST",
                            "/api/admin/v1/catalog/attributes",
                            Map.of(
                                    "code", "asset_color",
                                    "name", "Color",
                                    "type", "VARIANT",
                                    "inputType", "SINGLE",
                                    "values", List.of("Black")))
                    .get("id")
                    .asString();
            for (JsonNode a : admin.ok("GET", "/api/admin/v1/catalog/attributes", null)) {
                if (a.get("code").asString().equals("asset_color")) {
                    blackValue = a.get("values").get(0).get("valueId").asString();
                }
            }
            String root = admin.ok("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Asset Goods"))
                    .get("id")
                    .asString();
            leaf = admin.ok(
                            "POST",
                            "/api/admin/v1/catalog/categories",
                            Map.of("parentId", root, "name", "Asset Lamps", "taxCode", "txcd_99999999"))
                    .get("id")
                    .asString();
            brand = admin.ok("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Assetco"))
                    .get("id")
                    .asString();
        }
        int n = ++counter;
        String title = "Assetco Lamp " + n;
        String family = admin.ok(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId", leaf,
                                "brandId", brand,
                                "name", title,
                                "variantAttrIds", List.of(colorAttr)))
                .get("id")
                .asString();
        Map<String, Object> p = new HashMap<>();
        p.put("requestId", "asset-lamp-" + n);
        p.put("familyId", family);
        p.put("type", "GOODS");
        p.put("modelNumber", "AL-" + n);
        p.put("title", title);
        p.put("variantAttrs", List.of(Map.of("attrId", colorAttr, "valueId", blackValue)));
        p.put("attrs", List.of());
        p.put("weightLb", 2);
        p.put("mainImage", "http://localhost:9100/shop-media/product/lamp-" + n + ".jpg");
        p.put("detailHtml", "<p>Bright</p>");
        p.put("bulletPoints", List.of("Bright"));
        String productId = admin.ok("POST", "/api/admin/v1/product-library/products", p)
                .get("productId")
                .asString();
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", "AL-" + n);
        offer.put("productId", productId);
        offer.put("fulfillmentType", "PHYSICAL");
        offer.put(
                "returnPolicy",
                Map.of("returnable", true, "returnDays", 30, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        offer.put("publishIntent", true);
        String offerId =
                admin.ok("POST", "/api/admin/v1/offers", offer).get("offerId").asString();
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(admin.stockRow(offerId)).isNotNull());
        admin.ok(
                "POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        admin.ok(
                "POST",
                "/api/admin/v1/prices/changes",
                Map.of(
                        "requestId",
                        UUID.randomUUID().toString(),
                        "reason",
                        "asset",
                        "items",
                        List.of(Map.of(
                                "offerId",
                                offerId,
                                "type",
                                "REGULAR",
                                "amount",
                                Map.of("amount", "50.00", "currency", "USD")))));
        String warehouseId = admin.stockRow(offerId).get("warehouseId").asString();
        String no = admin.ok(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId",
                                UUID.randomUUID().toString(),
                                "warehouseId",
                                warehouseId,
                                "type",
                                "INBOUND",
                                "supplierName",
                                "Asset Supplier",
                                "lines",
                                List.of(Map.of("offerId", offerId, "quantity", "5", "unitCost", "20.00"))))
                .get("adjustmentNo")
                .asString();
        admin.ok("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(admin.ok("GET", "/api/admin/v1/offers/" + offerId, null)
                                .get("status")
                                .asString())
                        .isEqualTo("ON_SHELF"));
        return new Item(family, productId, offerId, warehouseId, title);
    }

    Buyer register(boolean marketing) throws Exception {
        String email = "asset." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        Browser b = new Browser();
        HttpResponse<String> sent = b.send("POST", "/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = json.readTree(sent.body()).get("challengeId").asString();
        Matcher code = Pattern.compile("(\\d{6})").matcher(mail.lastOtp(email).subject());
        assertThat(code.find()).isTrue();
        HttpResponse<String> verified = b.send(
                "POST",
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code.group(1)
                        + "\",\"marketingEmailOptIn\":" + marketing + "}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return new Buyer(
                Long.parseLong(json.readTree(verified.body()).get("userId").asString()), email, b);
    }

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        JsonNode getJson(String path) throws Exception {
            HttpResponse<String> r = send("GET", path, null);
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
            return json.readTree(r.body());
        }

        JsonNode ok(String method, String path, Object body) throws Exception {
            HttpResponse<String> r = send(method, path, body == null ? null : json.writeValueAsString(body));
            assertThat(r.statusCode())
                    .as(method + " " + path + " → " + r.body())
                    .isBetween(200, 299);
            return r.body().isEmpty() ? null : json.readTree(r.body());
        }

        void loginAdmin() throws Exception {
            JsonNode first = ok(
                    "POST",
                    "/api/admin/v1/auth/login",
                    Map.of("email", "admin@example.test", "password", "Test-Admin-Password-1"));
            ok(
                    "POST",
                    "/api/admin/v1/auth/mfa/enroll",
                    Map.of(
                            "enrollToken",
                            first.get("enrollToken").asString(),
                            "totp",
                            AccountFlowIntegrationTest.totp(
                                    first.get("totpSecret").asString(), 0)));
        }

        JsonNode stockRow(String offerId) throws Exception {
            for (JsonNode r : ok("GET", "/api/admin/v1/inventory/stocks?keyword=" + offerId, null)
                    .get("items")) {
                if (r.get("offerId").asString().equals(offerId)) {
                    return r;
                }
            }
            return null;
        }

        long subscribers(String offerId) throws Exception {
            return stockRow(offerId).get("stockAlertSubscribers").asLong();
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (!"GET".equals(method) && xsrf() == null) {
                http.send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
            }
            HttpRequest.Builder r = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Macintosh) Chrome/130.0")
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            if (!"GET".equals(method)) {
                r.header("X-XSRF-TOKEN", xsrf());
            }
            return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
