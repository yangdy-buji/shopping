package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.NotificationPrivacyApi;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.notification.api.SuppressionApi;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.user.api.ConsentApi;
import com.yuanyuan.user.api.ConsentPurpose;
import com.yuanyuan.user.api.ConsentStatus;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 迭代 6 切片 6B 通知偏好、退订与弃购邮件（真实 HTTP + Cookie，MySQL + Redis 容器；只有 CartApi.list 用替身，弃购候选的 SQL 走真实 cart_meta / parent_order）：
 * 注册同意 → 副本；偏好中心开关 → 证据与抑制名单；RFC 8058 一键退订（无 Cookie、无 CSRF）；营销发送关口；硬退信不被重新同意清除；
 * 弃购的开关、频控、已下单不发、失效不发；隐私删除与导出。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0", "shop.messaging.routes.email=capture"})
@ActiveProfiles({"web", "test"})
class NotificationPreferenceIntegrationTest {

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

    static final String CART_SUBJECT = "left items in your cart";

    @LocalServerPort
    int port;

    @Autowired
    CapturingEmail mail;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationContext context;

    @Autowired
    NotificationPreferenceApi preferences;

    @Autowired
    NotificationPrivacyApi privacy;

    @Autowired
    NotificationSendApi sender;

    @Autowired
    SuppressionApi suppressions;

    @Autowired
    ConsentApi consents;

    @MockitoBean
    CartApi carts;

    final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void cart() {
        when(carts.list(any())).thenReturn(cartOf("Blue Mug", "Red Mug", "Green Mug", "Black Mug"));
    }

    // ---------------------------------------------------------------- 同意与偏好中心

    @Test
    void signUpConsentIsCopiedAndPreferenceCenterKeepsConsentAsTheSingleSource() throws Exception {
        Buyer in = register(true);
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() ->
                        assertThat(copy(in.id)).as("ConsentChanged → 只读副本").isEqualTo(1));
        JsonNode items = in.browser
                .getJson("/api/buyer/v1/account/notification-preferences")
                .get("items");
        assertThat(item(items, "MARKETING_EMAIL").get("optedIn").asBoolean()).isTrue();
        assertThat(item(items, "MARKETING_SMS").get("available").asBoolean()).isFalse();
        assertThat(item(items, "REVIEW_INVITATION_EMAIL").get("optedIn").asBoolean())
                .as("邀评默认打开")
                .isTrue();

        // 关闭：consent_state 撤回 + 证据 + 抑制名单（范围 MARKETING），立即生效
        HttpResponse<String> off = in.browser.send(
                "PUT", "/api/buyer/v1/account/notification-preferences/MARKETING_EMAIL", "{\"optedIn\":false}");
        assertThat(off.statusCode()).as(off.body()).isEqualTo(200);
        assertThat(preferences.isOptedIn(in.id, PreferenceKey.MARKETING_EMAIL)).isFalse();
        assertThat(consents.current("USER", String.valueOf(in.id)).get(ConsentPurpose.MARKETING_EMAIL))
                .isEqualTo(ConsentStatus.WITHDRAWN);
        assertThat(consents.canSendMarketing(in.id, ConsentPurpose.MARKETING_EMAIL))
                .isFalse();
        assertThat(lastConsentSource(in.id)).isEqualTo("FORM");
        assertThat(suppressionScope(in.email)).isEqualTo("MARKETING");

        // 打开：清除退订记录
        HttpResponse<String> on = in.browser.send(
                "PUT", "/api/buyer/v1/account/notification-preferences/MARKETING_EMAIL", "{\"optedIn\":true}");
        assertThat(on.statusCode()).as(on.body()).isEqualTo(200);
        assertThat(suppressionScope(in.email)).isNull();
        assertThat(consents.canSendMarketing(in.id, ConsentPurpose.MARKETING_EMAIL))
                .isTrue();

        // 短信：只能关闭
        HttpResponse<String> sms = in.browser.send(
                "PUT", "/api/buyer/v1/account/notification-preferences/MARKETING_SMS", "{\"optedIn\":true}");
        assertThat(sms.statusCode()).as(sms.body()).isEqualTo(400);
        assertThat(sms.body()).contains("NOTIFY_PREFERENCE_NOT_AVAILABLE");

        // 未登录不能读偏好
        assertThat(new Browser()
                        .send("GET", "/api/buyer/v1/account/notification-preferences", null)
                        .statusCode())
                .isEqualTo(401);
    }

    @Test
    void marketingTemplatesAreGatedAndCarryOneClickHeadersAndFooter() throws Exception {
        Buyer no = register(false);
        NotificationSendApi.SendResult blocked = sendCart("R-" + UUID.randomUUID(), no);
        assertThat(blocked.status()).as("未同意不发").isEqualTo("SUPPRESSED");
        assertThat(sendLogError(blocked.messageNo())).isEqualTo("NOTIFY_MARKETING_NOT_CONSENTED");
        assertThat(mail.to(no.email, CART_SUBJECT)).isEmpty();

        Buyer yes = register(true);
        NotificationSendApi.SendResult ok = sendCart("R-" + UUID.randomUUID(), yes);
        assertThat(ok.status()).isEqualTo("SENT");
        OutboundMessage m = mail.to(yes.email, CART_SUBJECT).getLast();
        assertThat(m.promotional()).isTrue();
        assertThat(m.headers().get("List-Unsubscribe-Post")).isEqualTo("List-Unsubscribe=One-Click");
        assertThat(m.headers().get("List-Unsubscribe")).contains("/api/buyer/v1/notifications/unsubscribe?token=");
        assertThat(m.textBody())
                .contains("/unsubscribe?token=")
                .contains("/account/notifications")
                .contains("VoyageSeek LLC")
                .contains("30 N Gould St Ste N, Sheridan, WY 82801")
                .contains("promotional email");

        // 实体地址未配置：不发，记 FAILED
        setConfig("site.legal.address", "");
        try {
            NotificationSendApi.SendResult noAddress = sendCart("R-" + UUID.randomUUID(), yes);
            assertThat(noAddress.status()).isEqualTo("FAILED");
        } finally {
            setConfig("site.legal.address", "30 N Gould St Ste N, Sheridan, WY 82801");
        }
    }

    // ---------------------------------------------------------------- 一键退订

    @Test
    void oneClickUnsubscribeWorksWithoutCookiesAndHardBouncesSurviveReConsent() throws Exception {
        Buyer b = register(true);
        sendCart("R-" + UUID.randomUUID(), b);
        OutboundMessage m = mail.to(b.email, CART_SUBJECT).getLast();
        Matcher url = Pattern.compile("<([^>]+)>").matcher(m.headers().get("List-Unsubscribe"));
        assertThat(url.find()).isTrue();
        URI target = URI.create(url.group(1).replaceFirst("^https?://[^/]+", "http://localhost:" + port));

        // GET（邮件扫描器预取）不改变状态
        HttpClient noCookies = HttpClient.newHttpClient();
        HttpResponse<String> get =
                noCookies.send(HttpRequest.newBuilder(target).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(get.statusCode()).as(get.body()).isEqualTo(200);
        assertThat(get.body()).contains("MARKETING_EMAIL");
        assertThat(preferences.isOptedIn(b.id, PreferenceKey.MARKETING_EMAIL)).isTrue();

        // RFC 8058：无 Cookie、无 CSRF 头的表单 POST；重复无害
        for (int i = 0; i < 2; i++) {
            HttpResponse<String> post = noCookies.send(
                    HttpRequest.newBuilder(target)
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .POST(HttpRequest.BodyPublishers.ofString("List-Unsubscribe=One-Click"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(post.statusCode()).as(post.body()).isEqualTo(200);
        }
        assertThat(preferences.isOptedIn(b.id, PreferenceKey.MARKETING_EMAIL)).isFalse();
        assertThat(lastConsentSource(b.id)).isEqualTo("UNSUBSCRIBE_LINK");
        assertThat(suppressionScope(b.email)).isEqualTo("MARKETING");
        assertThat(sendCart("R-" + UUID.randomUUID(), b).status()).isEqualTo("SUPPRESSED");

        // 篡改的令牌
        HttpResponse<String> bad = noCookies.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port
                                + "/api/buyer/v1/notifications/unsubscribe?token=1.m.forged"))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(bad.body()).contains("NOTIFY_UNSUBSCRIBE_LINK_INVALID");

        // 事件后到不覆盖：ConsentChanged 已回写，状态仍为退订
        Thread.sleep(500);
        assertThat(preferences.isOptedIn(b.id, PreferenceKey.MARKETING_EMAIL)).isFalse();

        // 硬退信：范围 ALL，重新同意也不清除；事务类同样被拦
        suppressions.suppress("EMAIL", b.email, SuppressionApi.Reason.HARD_BOUNCE);
        assertThat(suppressionScope(b.email)).isEqualTo("ALL");
        preferences.update(b.id, PreferenceKey.MARKETING_EMAIL, true, null);
        assertThat(suppressionScope(b.email)).isEqualTo("ALL");
        assertThat(sendCart("R-" + UUID.randomUUID(), b).status()).isEqualTo("SUPPRESSED");
    }

    // ---------------------------------------------------------------- 弃购

    @Test
    void abandonedCartMailRespectsSwitchWindowFrequencyOrdersAndAvailability() throws Exception {
        Buyer b = register(true);
        await().atMost(Duration.ofSeconds(10)).until(() -> Integer.valueOf(1).equals(copy(b.id)));
        Buyer outOfWindow = register(true);
        Buyer ordered = register(true);
        Buyer guestLike = register(false);
        cartUpdated(b.id, 5);
        cartUpdated(outOfWindow.id, 2);
        cartUpdated(ordered.id, 5);
        cartUpdated(guestLike.id, 5);
        jdbc.sql("""
                        INSERT INTO parent_order (id, parent_order_no, user_id, source, total_item_amount, total_pay_amount,
                          pay_status, pay_deadline, submit_token, created_at, updated_at)
                        VALUES (?, ?, ?, 'CART', 1, 1, 'PAID', UTC_TIMESTAMP(3), ?, UTC_TIMESTAMP(3) - INTERVAL 4 HOUR, UTC_TIMESTAMP(3))""")
                .params(ordered.id, "P" + ordered.id, ordered.id, "T" + ordered.id)
                .update();
        Object service = context.getBean(Class.forName("com.yuanyuan.notification.application.AbandonedCartService"));

        // 默认关闭
        assertThat(run(service)).isZero();
        assertThat(mail.to(b.email, CART_SUBJECT)).isEmpty();

        setConfig("notification.abandoned-cart.enabled", "true");
        try {
            run(service);
            assertThat(mail.to(b.email, CART_SUBJECT)).hasSize(1);
            OutboundMessage m = mail.to(b.email, CART_SUBJECT).getFirst();
            assertThat(m.textBody())
                    .contains("Blue Mug")
                    .contains("Green Mug")
                    .doesNotContain("Black Mug")
                    .contains("and 1 more")
                    .contains("utm_campaign=abandoned_cart")
                    .doesNotContain("$");
            assertThat(mail.to(outOfWindow.email, CART_SUBJECT)).as("不到 4 小时").isEmpty();
            assertThat(mail.to(ordered.email, CART_SUBJECT)).as("此后有订单").isEmpty();
            assertThat(mail.to(guestLike.email, CART_SUBJECT)).as("未同意").isEmpty();

            // 频控：购物车又更新过，7 天内也不再发
            cartUpdated(b.id, 6);
            run(service);
            assertThat(mail.to(b.email, CART_SUBJECT)).hasSize(1);

            // 全部失效：不发
            Buyer invalid = register(true);
            when(carts.list(any())).thenReturn(cartOf());
            cartUpdated(invalid.id, 5);
            run(service);
            assertThat(mail.to(invalid.email, CART_SUBJECT)).isEmpty();
        } finally {
            setConfig("notification.abandoned-cart.enabled", "false");
        }
    }

    // ---------------------------------------------------------------- 隐私

    @Test
    void privacyExportAndEraseCoverPreferencesButKeepTheOptOutHash() throws Exception {
        Buyer b = register(true);
        await().atMost(Duration.ofSeconds(10)).until(() -> Integer.valueOf(1).equals(copy(b.id)));
        preferences.update(b.id, PreferenceKey.REVIEW_INVITATION_EMAIL, false, null);
        preferences.update(b.id, PreferenceKey.MARKETING_EMAIL, false, null);
        assertThat(privacy.exportPreferences("BUYER", b.id))
                .extracting(NotificationPrivacyApi.PreferenceExport::category)
                .contains("MARKETING", "REVIEW_INVITE");
        assertThat(privacy.erase("BUYER", b.id)).isGreaterThanOrEqualTo(2);
        assertThat(privacy.exportPreferences("BUYER", b.id)).isEmpty();
        assertThat(suppressionScope(b.email)).as("退订记录保留（只有哈希）").isEqualTo("MARKETING");
    }

    // ---------------------------------------------------------------- 工具

    NotificationSendApi.SendResult sendCart(String requestId, Buyer b) {
        return sender.sendNow(new NotificationSendApi.SendNowCommand(
                requestId,
                "ABANDONED_CART",
                "EMAIL",
                "BUYER",
                b.id,
                b.email,
                Map.of("items", "- Blue Mug", "moreItems", "", "cartUrl", "http://localhost/cart")));
    }

    static CartApi.CartResult cartOf(String... titles) {
        List<CartApi.CartLineView> lines = java.util.Arrays.stream(titles)
                .map(t -> new CartApi.CartLineView(
                        t,
                        1,
                        1,
                        1,
                        1,
                        "sku",
                        "NEW",
                        t,
                        null,
                        List.of(),
                        Quantity.ONE,
                        null,
                        null,
                        false,
                        true,
                        null,
                        null,
                        Map.of(),
                        List.of(),
                        List.of()))
                .toList();
        return new CartApi.CartResult(
                1,
                0,
                lines.isEmpty() ? List.of() : List.of(new CartApi.CartShopGroup(1, "Shop", lines, List.of())),
                List.of(),
                null,
                List.of(),
                Map.of(),
                Map.of(),
                List.of());
    }

    void cartUpdated(long userId, int hoursAgo) {
        jdbc.sql("""
                        INSERT INTO cart_meta (user_id, version, updated_at)
                        VALUES (?, 1, UTC_TIMESTAMP(3) - INTERVAL ? HOUR)
                        ON DUPLICATE KEY UPDATE updated_at = VALUES(updated_at)""").params(userId, hoursAgo).update();
    }

    Integer copy(long userId) {
        return jdbc.sql("""
                        SELECT opted_in FROM notification_preference
                         WHERE recipient_type = 'BUYER' AND recipient_id = ? AND category = 'MARKETING' AND channel = 'EMAIL'""").param(userId).query(Integer.class).optional().orElse(null);
    }

    String lastConsentSource(long userId) {
        return jdbc.sql("""
                        SELECT source FROM consent_record
                         WHERE subject_type = 'USER' AND subject_id = ? AND purpose = 'MARKETING_EMAIL'
                         ORDER BY created_at DESC, id DESC LIMIT 1""").param(String.valueOf(userId)).query(String.class).single();
    }

    String suppressionScope(String email) {
        return jdbc.sql("SELECT scope FROM suppression_list WHERE channel = 'EMAIL' AND address_hash = ?")
                .param(Hashes.emailHash(email))
                .query(String.class)
                .optional()
                .orElse(null);
    }

    String sendLogError(String messageNo) {
        return jdbc.sql("SELECT error_code FROM notification_send_log WHERE message_no = ?")
                .param(messageNo)
                .query(String.class)
                .single();
    }

    void setConfig(String key, String value) throws Exception {
        jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        SysConfig c = context.getBean(SysConfig.class);
        c.getClass().getMethod("invalidate").invoke(c);
    }

    static int run(Object service) throws Exception {
        java.lang.reflect.Method m = service.getClass().getDeclaredMethod("run");
        m.setAccessible(true);
        return (int) m.invoke(service);
    }

    static JsonNode item(JsonNode items, String key) {
        for (JsonNode n : items) {
            if (key.equals(n.get("key").asString())) {
                return n;
            }
        }
        throw new AssertionError("no item " + key);
    }

    record Buyer(long id, String email, Browser browser) {}

    Buyer register(boolean marketing) throws Exception {
        String email = "pref." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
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

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }
}
