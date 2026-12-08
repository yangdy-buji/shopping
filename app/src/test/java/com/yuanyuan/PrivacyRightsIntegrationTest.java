package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.cs.api.GuestContactApi;
import com.yuanyuan.events.promotion.CouponExpiring;
import com.yuanyuan.payment.api.SavedMethodApi;
import com.yuanyuan.user.api.BuyerLookupApi;
import com.yuanyuan.user.api.PrivacyAdminApi;
import com.yuanyuan.user.api.RiskApi;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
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
 * 一期收尾切片 U（用户、隐私与通知；设计变更 iteration-4 #300–#329）端到端（真实 HTTP + Cookie，MySQL + Redis 容器）。
 * 人机验证开启，siteverify 指向本类启动的本地桩（令牌 pass-token 通过、其他失败，不访问 Cloudflare）：
 * <ul>
 *   <li>A6 站点设置下发 provider 与站点 key；一次性邮箱发码 → 挑战 → 带令牌放行并回写 challenge_passed；</li>
 *   <li>A4 隐私同意限频 429 + Retry-After，游客重复退出请求合并；A5 游客联系表单（挑战、GUEST 工单、加密联系方式、回执不含正文）；</li>
 *   <li>A3 站内信（事件映射写入、列表、未读数、已读、全部已读、只能看自己的）；</li>
 *   <li>A1 访问请求派发 → 三个模块回执 → 自动完成 → 下载导出；注销（DELETE）→ 注销确认邮件 → 去标识化、会话失效、豁免模块登记保留；
 *       法律保留跳过删除；后台延期 / 驳回 / 同意查询；A2 改邮箱两步验证、通知原邮箱、撤销恢复；A8 按邮箱哈希识别买家；A7 一次性邮箱信号与合并身份退款风险。</li>
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.messaging.routes.email=capture",
            "shop.channel.turnstile.enabled=true",
            "shop.channel.turnstile.site-key=1x00000000000000000000AA",
            "shop.channel.turnstile.secret-key=1x0000000000000000000000000000000AA",
            "shop.notification.ops-email=privacy-ops@example.test"
        })
@ActiveProfiles({"web", "test"})
class PrivacyRightsIntegrationTest {

    static final HttpServer TURNSTILE = startTurnstile();

    static HttpServer startTurnstile() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/siteverify", ex -> {
                String form = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                byte[] b = (form.contains("response=pass-token")
                                ? "{\"success\":true,\"error-codes\":[]}"
                                : "{\"success\":false,\"error-codes\":[\"invalid-input-response\"]}")
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
                ex.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 支付处理器在渠道解除已保存的卡（一期收尾切片 F #398）：stripe-mock，不连真实 Stripe。 */
    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = SharedContainers.stripeMock();

    @DynamicPropertySource
    static void turnstile(DynamicPropertyRegistry r) {
        r.add(
                "shop.channel.turnstile.verify-url",
                () -> "http://127.0.0.1:" + TURNSTILE.getAddress().getPort() + "/siteverify");
        STRIPE_MOCK.start();
        r.add(
                "shop.channel.stripe.base-url",
                () -> "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111));
        r.add("shop.channel.stripe.api-key", () -> "sk_test_123");
    }

    @AfterAll
    static void stopTurnstile() {
        TURNSTILE.stop(0);
        STRIPE_MOCK.stop();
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

        OutboundMessage last(String to) {
            for (int i = sent.size() - 1; i >= 0; i--) {
                if (sent.get(i).to().equals(to)) {
                    return sent.get(i);
                }
            }
            throw new AssertionError("no email to " + to);
        }

        List<OutboundMessage> to(String to) {
            return sent.stream().filter(m -> m.to().equals(to)).toList();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    CapturingEmail mail;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    PrivacyAdminApi privacyAdmin;

    @Autowired
    GuestContactApi guestContacts;

    @Autowired
    BuyerLookupApi lookup;

    @Autowired
    RiskApi risk;

    @Autowired
    SavedMethodApi savedMethods;

    @Autowired
    org.springframework.context.ApplicationContext appContext;

    final JsonMapper json = JsonMapper.builder().build();

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        final String ip;

        Browser() {
            this("198.51.100." + (10 + (int) (Math.random() * 200)));
        }

        Browser(String ip) {
            this.ip = ip;
        }

        HttpResponse<String> get(String path) throws Exception {
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("X-Forwarded-For", ip)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-Forwarded-For", ip)
                            .header("User-Agent", "Mozilla/5.0 (Macintosh) Chrome/130.0")
                            .header("X-XSRF-TOKEN", xsrf())
                            .POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body))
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

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    static String match(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as(text).isTrue();
        return m.group(1);
    }

    long login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = match(mail.last(email).subject(), "(\\d{6})");
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return Long.parseLong(body(verified).get("userId").asString());
    }

    void setConfig(String key, String value) {
        int n = jdbc.sql("UPDATE sys_config SET config_value = ? WHERE config_key = ?")
                .params(value, key)
                .update();
        if (n == 0) {
            jdbc.sql(
                            "INSERT INTO sys_config (config_key, config_value, value_type, description, created_at, updated_at)"
                                    + " VALUES (?, ?, 'INT', 'test', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                    .params(key, value)
                    .update();
        }
    }

    // ---------------------------------------------------------------- A6 / A7

    @Test
    void turnstileChallengeForDisposableEmailPassesWithAVerifiedToken() throws Exception {
        Browser b = new Browser("203.0.113.61");
        HttpResponse<String> settings = b.get("/api/buyer/v1/site/settings");
        assertThat(body(settings).get("challengeProvider").asString()).isEqualTo("TURNSTILE");
        assertThat(body(settings).get("challengeSiteKey").asString()).isEqualTo("1x00000000000000000000AA");

        String email = "burner." + UUID.randomUUID().toString().substring(0, 8) + "@mailinator.com";
        HttpResponse<String> first = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(first.statusCode()).as(first.body()).isEqualTo(429);
        assertThat(body(first).get("code").asString()).isEqualTo("RISK_CHALLENGE_REQUIRED");
        assertThat(body(first).get("details").get("challengeProvider").asString())
                .isEqualTo("TURNSTILE");

        HttpResponse<String> bad =
                b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\",\"challengeToken\":\"wrong\"}");
        assertThat(bad.statusCode()).isEqualTo(429);

        HttpResponse<String> passed = b.post(
                "/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\",\"challengeToken\":\"pass-token\"}");
        assertThat(passed.statusCode()).as(passed.body()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM risk_decision WHERE scene = 'SEND_OTP' AND decision = 'CHALLENGE'"
                                + " AND challenge_passed = 1 AND reasons LIKE '%DISPOSABLE_EMAIL%'")
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        // 直接调用：注册场景同样命中一次性邮箱信号
        RiskApi.RiskAssessment a = risk.assess(new RiskApi.RiskAssessRequest(
                "it-signup-" + UUID.randomUUID(),
                RiskApi.RiskScene.SIGN_UP,
                "VISITOR",
                "x",
                "someone@sub.yopmail.com",
                null,
                "203.0.113.62",
                null,
                null,
                Map.of()));
        assertThat(a.verdict()).isEqualTo(RiskApi.RiskVerdict.CHALLENGE);
        assertThat(a.reasonCodes()).contains("DISPOSABLE_EMAIL");
        assertThat(a.challengeProvider()).isEqualTo("TURNSTILE");
    }

    @Test
    void refundRiskCountsAccountsThatShareAnIdentity() {
        long a = 910_001L;
        long b = 910_002L;
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        for (long u : List.of(a, b)) {
            jdbc.sql("INSERT INTO risk_identity_link VALUES ('DEVICE', ?, ?, ?, ?)")
                    .params("d".repeat(64), u, now, now)
                    .update();
        }
        for (int i = 0; i < 2; i++) {
            jdbc.sql("INSERT INTO refund_risk_event (id, user_id, kind, biz_no, amount, currency, occurred_at)"
                            + " VALUES (?, ?, 'INR', ?, 0, 'USD', ?)")
                    .params(920_000L + i, b, "AS-IT-" + i, now)
                    .update();
        }
        RiskApi.RefundRiskView view = risk.refundRisk(a);
        assertThat(view.abuseListed()).as("账号 a 自己没有申诉，但与 b 共用设备").isTrue();
        assertThat(view.inrCount90d()).isEqualTo(2);
        assertThat(risk.refundRisk(910_003L).abuseListed()).isFalse();
    }

    // ---------------------------------------------------------------- A4 / A5

    @Test
    void publicPrivacyEndpointsAreRateLimitedAndRepeatedOptOutsMerge() throws Exception {
        setConfig("web.rate.consent.per-subject", "2");
        Browser guest = new Browser("203.0.113.71");
        String visitor = "visitor-" + UUID.randomUUID().toString().substring(0, 8);
        String consent =
                "{\"visitorId\":\"" + visitor + "\",\"analytics\":true,\"advertising\":false,\"textVersion\":\"v1\"}";
        assertThat(guest.post("/api/buyer/v1/privacy/consents", consent).statusCode())
                .isEqualTo(200);
        assertThat(guest.post("/api/buyer/v1/privacy/consents", consent).statusCode())
                .isEqualTo(200);
        HttpResponse<String> limited = guest.post("/api/buyer/v1/privacy/consents", consent);
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(body(limited).get("code").asString()).isEqualTo("COMMON_RATE_LIMITED");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        setConfig("web.rate.consent.per-subject", "20");

        String first = body(guest.post(
                        "/api/buyer/v1/privacy/requests",
                        "{\"requestId\":\"opt-1-" + visitor + "\",\"type\":\"OPT_OUT_SALE\",\"visitorId\":\"" + visitor
                                + "\"}"))
                .get("requestNo")
                .asString();
        String second = body(guest.post(
                        "/api/buyer/v1/privacy/requests",
                        "{\"requestId\":\"opt-2-" + visitor + "\",\"type\":\"OPT_OUT_SALE\",\"visitorId\":\"" + visitor
                                + "\"}"))
                .get("requestNo")
                .asString();
        assertThat(second).as("同一访客重复退出合并为同一请求").isEqualTo(first);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM privacy_request WHERE subject_visitor_id = ?")
                        .param(visitor)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void guestContactFormNeedsAChallengeCreatesAGuestCaseAndSendsAReceiptWithoutTheMessage() throws Exception {
        Browser guest = new Browser("203.0.113.81");
        String email = "guest." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        String form = "{\"requestId\":\"gc-" + email + "\",\"email\":\"" + email
                + "\",\"topic\":\"ACCESSIBILITY\",\"subject\":\"Screen reader issue\",\"content\":\"SECRET-BODY-123\"";
        HttpResponse<String> noToken = guest.post("/api/buyer/v1/cs/contact", form + "}");
        assertThat(noToken.statusCode()).isEqualTo(429);
        assertThat(body(noToken).get("details").get("challengeProvider").asString())
                .isEqualTo("TURNSTILE");

        HttpResponse<String> ok = guest.post("/api/buyer/v1/cs/contact", form + ",\"challengeToken\":\"pass-token\"}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        String caseNo = body(ok).get("caseNo").asString();
        assertThat(jdbc.sql("SELECT requester_type, priority FROM cs_case WHERE case_no = ?")
                        .param(caseNo)
                        .query((rs, i) -> rs.getString(1) + "/" + rs.getString(2))
                        .single())
                .isEqualTo("GUEST/P2");
        assertThat(jdbc.sql("SELECT email_hash FROM cs_contact WHERE case_no = ?")
                        .param(caseNo)
                        .query(String.class)
                        .single())
                .isEqualTo(Hashes.emailHash(email));
        assertThat(guestContacts.revealContact(caseNo).email()).isEqualTo(email);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            OutboundMessage receipt = mail.last(email);
            assertThat(receipt.subject()).contains(caseNo);
            assertThat(receipt.textBody()).doesNotContain("SECRET-BODY-123").contains("2 business days");
        });
        // 同一 requestId 重放不重复建单
        HttpResponse<String> again =
                guest.post("/api/buyer/v1/cs/contact", form + ",\"challengeToken\":\"pass-token\"}");
        assertThat(body(again).get("caseNo").asString()).isEqualTo(caseNo);
        assertThat(body(again).get("created").asBoolean()).isFalse();
    }

    // ---------------------------------------------------------------- A3

    @Test
    void inboxMessagesAreWrittenFromEventsAndCanBeMarkedRead() throws Exception {
        Browser b = new Browser();
        long uid = login(b, "inbox." + UUID.randomUUID().toString().substring(0, 8) + "@example.test");
        Browser other = new Browser();
        login(other, "inbox.other." + UUID.randomUUID().toString().substring(0, 8) + "@example.test");
        for (long coupon : List.of(1L, 2L)) {
            tx.executeWithoutResult(s -> publisher.publishEvent(new CouponExpiring(
                    DomainEvent.newEventId(),
                    "C" + coupon,
                    Instant.now(),
                    uid * 10 + coupon,
                    uid,
                    "Holiday $5 off",
                    Instant.now().plus(Duration.ofDays(2)),
                    null,
                    null)));
        }
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(body(b.get("/api/buyer/v1/inbox/unread-count"))
                                .get("unread")
                                .asLong())
                        .isEqualTo(2));
        JsonNode list = body(b.get("/api/buyer/v1/inbox?size=10"));
        assertThat(list.get("total").asLong()).isEqualTo(2);
        assertThat(list.get("items").get(0).get("title").asString()).isEqualTo("Your coupon expires soon");
        assertThat(list.get("items").get(0).get("link").asString()).isEqualTo("/account/coupons");
        String id = list.get("items").get(0).get("id").asString();

        // 按分类筛选与单条详情（cn-#56）：分类只认目录里的值，别人的消息 404
        String category = list.get("items").get(0).get("category").asString();
        String otherCategory = "MARKETING".equals(category) ? "TRANSACTIONAL" : "MARKETING";
        assertThat(body(b.get("/api/buyer/v1/inbox?category=" + category))
                        .get("total")
                        .asLong())
                .isEqualTo(2);
        assertThat(body(b.get("/api/buyer/v1/inbox?category=" + otherCategory))
                        .get("total")
                        .asLong())
                .isZero();
        assertThat(body(b.get("/api/buyer/v1/inbox/unread-count?category=" + category))
                        .get("unread")
                        .asLong())
                .isEqualTo(2);
        assertThat(body(b.get("/api/buyer/v1/inbox/unread-count?category=" + otherCategory))
                        .get("unread")
                        .asLong())
                .isZero();
        assertThat(b.get("/api/buyer/v1/inbox?category=OTHER").statusCode()).isEqualTo(400);
        JsonNode one = body(b.get("/api/buyer/v1/inbox/" + id));
        assertThat(one.get("id").asString()).isEqualTo(id);
        assertThat(one.get("title").asString()).isEqualTo("Your coupon expires soon");
        assertThat(one.get("read").asBoolean()).isFalse();
        assertThat(other.get("/api/buyer/v1/inbox/" + id).statusCode()).isEqualTo(404);
        assertThat(b.get("/api/buyer/v1/inbox/not-a-number").statusCode()).isEqualTo(404);

        // 别人不能标记我的消息；也看不到
        assertThat(body(other.post("/api/buyer/v1/inbox/read", "{\"ids\":[\"" + id + "\"]}"))
                        .get("marked")
                        .asInt())
                .isZero();
        assertThat(body(other.get("/api/buyer/v1/inbox")).get("total").asLong()).isZero();

        assertThat(body(b.post("/api/buyer/v1/inbox/read", "{\"ids\":[\"" + id + "\"]}"))
                        .get("marked")
                        .asInt())
                .isEqualTo(1);
        assertThat(body(b.get("/api/buyer/v1/inbox/unread-count")).get("unread").asLong())
                .isEqualTo(1);
        assertThat(body(b.post("/api/buyer/v1/inbox/read-all", null))
                        .get("marked")
                        .asInt())
                .isEqualTo(1);
        assertThat(body(b.get("/api/buyer/v1/inbox?unreadOnly=true"))
                        .get("total")
                        .asLong())
                .isZero();
        assertThat(new Browser().get("/api/buyer/v1/inbox").statusCode()).isEqualTo(401);
    }

    // ---------------------------------------------------------------- A1 / A2 / A8

    @Test
    void accessRequestIsDispatchedCompletedAndDownloadable() throws Exception {
        Browser b = new Browser();
        String email = "access." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        long uid = login(b, email);
        assertThat(lookup.buyerIdByEmailHash(Hashes.emailHash(email))).contains(uid);

        HttpResponse<String> r =
                b.post("/api/buyer/v1/privacy/requests", "{\"requestId\":\"acc-" + uid + "\",\"type\":\"ACCESS\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String no = body(r).get("requestNo").asString();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(status(no)).as(() -> tasksOf(no)).isEqualTo("COMPLETED"));
        assertThat(jdbc.sql("SELECT GROUP_CONCAT(CONCAT(module, ':', status) ORDER BY module) FROM privacy_task"
                                + " WHERE request_no = ?")
                        .param(no)
                        .query(String.class)
                        .single())
                .isEqualTo("cs:DONE,fulfillment:DONE,notification:DONE,payment:DONE,product:DONE,trade:DONE,user:DONE");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.last(email).subject()).contains("complete"));

        JsonNode mine = body(b.get("/api/buyer/v1/privacy/requests"));
        assertThat(mine.get(0).get("downloadable").asBoolean()).isTrue();
        HttpResponse<String> export = b.get("/api/buyer/v1/privacy/requests/" + no + "/export");
        assertThat(export.statusCode()).as(export.body()).isEqualTo(200);
        assertThat(export.headers().firstValue("Content-Disposition").orElse(""))
                .contains("attachment");
        assertThat(body(export).get("account").get("profile").get("email").asString())
                .isEqualTo(email);
        // 已保存的支付方式一并导出（一期收尾切片 F #398；此账号没有保存卡）
        assertThat(body(export).get("savedPaymentMethods").isArray()).isTrue();
        // 评价一并导出（迭代 5 切片 5B；此账号没有评价）
        assertThat(body(export).get("reviews").isArray()).isTrue();
        // 别人的请求下载不了
        Browser other = new Browser();
        login(other, "access.other." + UUID.randomUUID().toString().substring(0, 8) + "@example.test");
        assertThat(other.get("/api/buyer/v1/privacy/requests/" + no + "/export").statusCode())
                .isEqualTo(404);

        // 后台详情与同意查询
        PrivacyAdminApi.PrivacyRequestDetail d = privacyAdmin.detail(no);
        assertThat(d.tasks()).hasSize(7);
        assertThat(privacyAdmin.consents("USER", String.valueOf(uid)).current()).isNotEmpty();
    }

    /** data_inventory 登记的字段都是实际列（变更 iteration-5 #332，防再次过时）。 */
    @Test
    void dataInventoryFieldsAreRealColumns() {
        java.util.List<String> bad = new java.util.ArrayList<>();
        jdbc.sql("SELECT table_name, field_name FROM data_inventory")
                .query()
                .listOfRows()
                .forEach(r -> {
                    String table = String.valueOf(r.get("table_name"));
                    java.util.Set<String> columns = new java.util.HashSet<>(jdbc.sql(
                                    "SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE()"
                                            + " AND table_name = ?")
                            .param(table)
                            .query(String.class)
                            .list());
                    if (columns.isEmpty()) {
                        bad.add(table + " 表不存在");
                    }
                    for (String f : String.valueOf(r.get("field_name")).split(",")) {
                        if (!columns.contains(f.strip())) {
                            bad.add(table + "." + f.strip());
                        }
                    }
                });
        assertThat(bad).isEmpty();
    }

    @Test
    void closingTheAccountDeidentifiesItAfterSendingTheConfirmation() throws Exception {
        Browser b = new Browser();
        String email = "close." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        long uid = login(b, email);
        // 一张自己的站内咨询：注销后匿名化
        HttpResponse<String> inquiry = b.post(
                "/api/buyer/v1/cs/cases",
                "{\"requestId\":\"inq-" + uid + "\",\"subType\":\"OTHER\",\"subject\":\"My address 1 Main St\","
                        + "\"content\":\"PRIVATE-TEXT\"}");
        assertThat(inquiry.statusCode()).as(inquiry.body()).isEqualTo(200);
        String caseNo = body(inquiry).get("caseNo").asString();

        // 购物车：删除后不留存（变更 iteration-5 #330）
        jdbc.sql("INSERT INTO cart_meta (user_id, version, updated_at) VALUES (?, 1, UTC_TIMESTAMP(3))")
                .param(uid)
                .update();
        jdbc.sql("INSERT INTO cart_item (id, user_id, seller_id, product_id, offer_id, quantity, selected, attr_key,"
                        + " add_price, currency, created_at, updated_at)"
                        + " VALUES (?, ?, 1, 1, 1, 1, 1, '', 1.00, 'USD', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(uid, uid)
                .update();

        JsonNode check = body(b.get("/api/buyer/v1/account/closure-check"));
        assertThat(check.get("canClose").asBoolean()).isTrue();
        assertThat(check.get("reauthRequired").asBoolean()).isFalse();
        assertThat(b.post("/api/buyer/v1/account/close", "{\"requestId\":\"close-" + uid + "\",\"confirm\":false}")
                        .statusCode())
                .isEqualTo(400);
        HttpResponse<String> closed =
                b.post("/api/buyer/v1/account/close", "{\"requestId\":\"close-" + uid + "\",\"confirm\":true}");
        assertThat(closed.statusCode()).as(closed.body()).isEqualTo(200);
        String no = body(closed).get("requestNo").asString();
        assertThat(b.get("/api/buyer/v1/auth/session").statusCode())
                .as("当前会话已登出")
                .isEqualTo(401);

        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(status(no)).as(() -> tasksOf(no)).isEqualTo("COMPLETED"));
        // 关闭确认邮件在任务完成后异步发出，等它到达
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mail.last(email).subject()).isEqualTo("Your account has been closed"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cart_item WHERE user_id = ?")
                        .param(uid)
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cart_meta WHERE user_id = ?")
                        .param(uid)
                        .query(Integer.class)
                        .single())
                .isZero();
        Map<String, Object> user = jdbc.sql("SELECT email, status, closed_at FROM `user` WHERE id = ?")
                .param(uid)
                .query()
                .singleRow();
        assertThat(user.get("email")).isNull();
        assertThat(user.get("status")).isEqualTo("CLOSED");
        assertThat(user.get("closed_at")).isNotNull();
        assertThat(jdbc.sql("SELECT subject FROM cs_case WHERE case_no = ?")
                        .param(caseNo)
                        .query(String.class)
                        .single())
                .isEqualTo("[removed at customer request]");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cs_case_event WHERE case_no = ? AND content LIKE '%PRIVATE-TEXT%'")
                        .param(caseNo)
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT status FROM privacy_task WHERE request_no = ? AND module = 'trade'")
                        .param(no)
                        .query(String.class)
                        .single())
                .isEqualTo("DONE");
        assertThat(jdbc.sql("SELECT completion_note FROM privacy_request WHERE request_no = ?")
                        .param(no)
                        .query(String.class)
                        .single())
                .contains("tax and accounting");
        // 回执不能被截成半句（变更 iteration-5 #280）：每个模块的保留原因都完整进入完成说明
        String note = jdbc.sql("SELECT completion_note FROM privacy_request WHERE request_no = ?")
                .param(no)
                .query(String.class)
                .single();
        assertThat(jdbc.sql(
                                "SELECT retained_reason FROM privacy_task WHERE request_no = ? AND retained_reason IS NOT NULL")
                        .param(no)
                        .query(String.class)
                        .list())
                .isNotEmpty()
                .allSatisfy(reason -> assertThat(note).contains(reason.trim()));
        // 已注销的邮箱可以重新注册（新账号，新 id）
        assertThat(login(new Browser(), email)).isNotEqualTo(uid);
    }

    /**
     * 一期收尾切片 F（变更 iteration-4 #398、#399，检查表 D2）：注销时支付模块处理器在渠道（stripe-mock）解除已保存的卡、删除本地记录、
     * 渠道客户去标识（user_id → -id；两个账号先后注销不冲突唯一键），回执齐全后请求自动完成；注销后已保存的卡不能再用。
     */
    @Test
    void closingTheAccountDetachesSavedCardsAndDeidentifiesThePaymentCustomer() throws Exception {
        long[] customers = new long[2];
        for (int i = 0; i < 2; i++) {
            Browser b = new Browser();
            long uid =
                    login(b, "cards." + i + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.test");
            // id 基数用独立的正随机数（雪花 uid x 10 可能溢出为负，测不到“user_id 改为负数即去标识”）
            long base = java.util.concurrent.ThreadLocalRandom.current()
                    .nextLong(1_000_000_000L, 4_000_000_000_000_000_000L);
            long customerId = base;
            customers[i] = customerId;
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            jdbc.sql("INSERT INTO pay_customer (id, payer_type, user_id, provider, channel_customer_id, created_at)"
                            + " VALUES (?, 'BUYER', ?, 'stripe', ?, ?)")
                    .params(customerId, uid, "cus_priv" + uid, now)
                    .update();
            for (String status : List.of("ACTIVE", "ACTIVE", "DETACHED")) {
                long id = base
                        + 1
                        + jdbc.sql("SELECT COUNT(*) FROM saved_payment_method WHERE user_id = ?")
                                .param(uid)
                                .query(Long.class)
                                .single();
                jdbc.sql("INSERT INTO saved_payment_method (id, payer_type, user_id, provider, channel_customer_id,"
                                + " channel_pm_id, method, brand, last4, exp_month, exp_year, fingerprint, usage_scope,"
                                + " is_default, status, created_at, updated_at) VALUES (?, 'BUYER', ?, 'stripe', ?, ?, 'CARD',"
                                + " 'visa', '4242', 12, 2030, ?, 'ON_SESSION', 0, ?, ?, ?)")
                        .params(id, uid, "cus_priv" + uid, "pm_priv" + id, "fp" + id, status, now, now)
                        .update();
            }
            List<com.yuanyuan.payment.api.PaymentApi.SavedMethodView> before = savedMethods.listSavedMethods(uid);
            assertThat(before).hasSize(2);

            HttpResponse<String> closed =
                    b.post("/api/buyer/v1/account/close", "{\"requestId\":\"cards-" + uid + "\",\"confirm\":true}");
            assertThat(closed.statusCode()).as(closed.body()).isEqualTo(200);
            String no = body(closed).get("requestNo").asString();
            await().atMost(Duration.ofSeconds(30))
                    .untilAsserted(
                            () -> assertThat(status(no)).as(() -> tasksOf(no)).isEqualTo("COMPLETED"));
            Map<String, Object> task = jdbc.sql(
                            "SELECT status, retained_reason FROM privacy_task WHERE request_no = ? AND module = 'payment'")
                    .param(no)
                    .query()
                    .singleRow();
            assertThat(task.get("status")).isEqualTo("DONE");
            assertThat((String) task.get("retained_reason")).contains("7 years");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM saved_payment_method WHERE user_id = ?")
                            .param(uid)
                            .query(Long.class)
                            .single())
                    .isZero();
            Map<String, Object> c = jdbc.sql("SELECT user_id, erased_at FROM pay_customer WHERE id = ?")
                    .param(customerId)
                    .query()
                    .singleRow();
            assertThat(((Number) c.get("user_id")).longValue()).isEqualTo(-customerId);
            assertThat(c.get("erased_at")).isNotNull();
            // 注销后已保存的卡不能再用：列表为空，按 id 操作视为不存在
            assertThat(savedMethods.listSavedMethods(uid)).isEmpty();
            long gone = before.get(0).id();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> savedMethods.setDefault(uid, gone))
                    .hasFieldOrPropertyWithValue("code", "PAY_METHOD_NOT_FOUND");
        }
        assertThat(customers[0]).isNotEqualTo(customers[1]);
    }

    @Test
    void legalHoldSkipsDeletionAndAdminCanExtendAndReject() throws Exception {
        Browser b = new Browser();
        String email = "hold." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        long uid = login(b, email);
        PrivacyAdminApi.LegalHoldView hold = privacyAdmin.createHold("USER", String.valueOf(uid), "Litigation", 1L);
        assertThat(hold.holdNo()).startsWith("LH");

        HttpResponse<String> r =
                b.post("/api/buyer/v1/privacy/requests", "{\"requestId\":\"del-" + uid + "\",\"type\":\"DELETE\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String no = body(r).get("requestNo").asString();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(status(no)).as(() -> tasksOf(no)).isEqualTo("COMPLETED"));
        assertThat(jdbc.sql("SELECT email FROM `user` WHERE id = ?")
                        .param(uid)
                        .query(String.class)
                        .single())
                .as("法律保留：不删除")
                .isEqualTo(email);
        assertThat(jdbc.sql("SELECT retained_reason FROM privacy_task WHERE request_no = ? AND module = 'user'")
                        .param(no)
                        .query(String.class)
                        .single())
                .contains("legal hold");
        privacyAdmin.releaseHold(hold.holdNo(), "Case settled", 1L);
        assertThat(privacyAdmin.listHolds(true)).noneMatch(h -> h.holdNo().equals(hold.holdNo()));

        // 更正请求：后台延期一次（通知买家）、第二次拒绝，然后驳回
        Browser c = new Browser();
        String email2 = "correct." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        long uid2 = login(c, email2);
        String no2 = body(c.post(
                        "/api/buyer/v1/privacy/requests", "{\"requestId\":\"cor-" + uid2 + "\",\"type\":\"CORRECT\"}"))
                .get("requestNo")
                .asString();
        PrivacyAdminApi.PrivacyRequestDetail extended = privacyAdmin.extend(no2, 30, "Need documents", 1L);
        assertThat(extended.summary().extendedDueAt()).isNotNull();
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.last(email2).subject()).contains("more time"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> privacyAdmin.extend(no2, 10, "again", 1L))
                .hasFieldOrPropertyWithValue("code", "PRIVACY_ALREADY_EXTENDED");
        PrivacyAdminApi.PrivacyRequestDetail rejected = privacyAdmin.reject(no2, "Could not verify", 1L);
        assertThat(rejected.summary().status().name()).isEqualTo("REJECTED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action LIKE 'privacy:%' AND target_id IN (?, ?)")
                        .params(no2, hold.holdNo())
                        .query(Integer.class)
                        .single())
                .isGreaterThanOrEqualTo(4);
    }

    /** 后台人工标记的备注只给内部看：不进 retained_reason、不进完成说明与买家邮件（变更 iteration-5 #770）。 */
    @Test
    void manualTaskNoteStaysInternalAndNeverReachesTheBuyer() throws Exception {
        Browser b = new Browser();
        String email = "mark." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        long uid = login(b, email);
        String no = body(b.post(
                        "/api/buyer/v1/privacy/requests", "{\"requestId\":\"mark-" + uid + "\",\"type\":\"CORRECT\"}"))
                .get("requestNo")
                .asString();
        PrivacyAdminApi.PrivacyRequestDetail done =
                privacyAdmin.markTask(no, "user", "CORRECT", "DONE", "内部核对备注 internal-only", 1L);
        assertThat(done.summary().status().name()).isEqualTo("COMPLETED");
        assertThat(done.completionNote()).isNull();
        assertThat(done.tasks()).singleElement().satisfies(t -> {
            assertThat(t.retainedReason()).isNull();
            assertThat(t.handlerNote()).isEqualTo("内部核对备注 internal-only");
        });
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.last(email).subject()).contains("complete"));
        assertThat(mail.last(email).textBody()).doesNotContain("internal-only").doesNotContain("kept as required");
    }

    @Test
    void changingTheEmailNeedsBothCodesNotifiesTheOldAddressAndCanBeUndone() throws Exception {
        Browser b = new Browser();
        String oldEmail = "change." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        String newEmail = "changed." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        long uid = login(b, oldEmail);

        HttpResponse<String> start = b.post("/api/buyer/v1/auth/email-change/start", null);
        assertThat(start.statusCode()).as(start.body()).isEqualTo(200);
        String changeNo = body(start).get("changeNo").asString();
        String oldChallenge = body(start).get("challengeId").asString();
        String oldCode = match(mail.last(oldEmail).subject(), "(\\d{6})");

        HttpResponse<String> current = b.post(
                "/api/buyer/v1/auth/email-change/confirm-current",
                "{\"changeNo\":\"" + changeNo + "\",\"challengeId\":\"" + oldChallenge + "\",\"code\":\"" + oldCode
                        + "\",\"newEmail\":\"" + newEmail + "\"}");
        assertThat(current.statusCode()).as(current.body()).isEqualTo(200);
        String newChallenge = body(current).get("challengeId").asString();
        String newCode = match(mail.last(newEmail).subject(), "(\\d{6})");

        HttpResponse<String> done = b.post(
                "/api/buyer/v1/auth/email-change/confirm-new",
                "{\"changeNo\":\"" + changeNo + "\",\"challengeId\":\"" + newChallenge + "\",\"code\":\"" + newCode
                        + "\"}");
        assertThat(done.statusCode()).as(done.body()).isEqualTo(200);
        assertThat(b.get("/api/buyer/v1/auth/session").statusCode())
                .as("当前会话换新 id 后仍登录")
                .isEqualTo(200);
        assertThat(email(uid)).isEqualTo(newEmail);

        OutboundMessage notice = await().atMost(Duration.ofSeconds(10))
                .until(
                        () -> mail.to(oldEmail).stream()
                                .filter(m -> m.subject().contains("was changed"))
                                .findFirst()
                                .orElse(null),
                        java.util.Objects::nonNull);
        assertThat(notice.textBody()).doesNotContain(newEmail);
        String token = match(notice.textBody(), "token=([A-Za-z0-9_-]+)");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.last(newEmail).subject()).contains("confirmed"));

        HttpResponse<String> undo =
                new Browser().post("/api/buyer/v1/auth/email-change/undo", "{\"token\":\"" + token + "\"}");
        assertThat(body(undo).get("reverted").asBoolean()).isTrue();
        assertThat(email(uid)).isEqualTo(oldEmail);
        assertThat(b.get("/api/buyer/v1/auth/session").statusCode())
                .as("撤销后全部设备登出")
                .isEqualTo(401);
        assertThat(body(new Browser().post("/api/buyer/v1/auth/email-change/undo", "{\"token\":\"" + token + "\"}"))
                        .get("reverted")
                        .asBoolean())
                .as("令牌一次性")
                .isFalse();
    }

    // ---------------------------------------------------------------- worker 任务

    Object job(String className) throws Exception {
        return appContext.getAutowireCapableBeanFactory().createBean(Class.forName(className));
    }

    void invoke(Object target, String method, Object... args) throws Exception {
        for (java.lang.reflect.Method m : target.getClass().getMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                m.invoke(target, args);
                return;
            }
        }
        for (java.lang.reflect.Method m : target.getClass().getDeclaredMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                m.setAccessible(true);
                m.invoke(target, args);
                return;
            }
        }
        throw new AssertionError("no method " + method);
    }

    @Test
    void dueReminderAndRetentionJobsRespectExtensionsAndLegalHolds() throws Exception {
        String ops = "privacy-ops@example.test";
        Browser b = new Browser();
        long uid = login(b, "due." + UUID.randomUUID().toString().substring(0, 8) + "@example.test");
        String no = body(b.post(
                        "/api/buyer/v1/privacy/requests", "{\"requestId\":\"due-" + uid + "\",\"type\":\"CORRECT\"}"))
                .get("requestNo")
                .asString();
        jdbc.sql("UPDATE privacy_request SET due_at = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 3 DAY) WHERE request_no = ?")
                .param(no)
                .update();
        // 工作台待办计数（用户模块的 TodoCountApi 实现，变更 iteration-4 #326）
        com.yuanyuan.common.todo.TodoCountApi todo =
                appContext.getBeansOfType(com.yuanyuan.common.todo.TodoCountApi.class).values().stream()
                        .filter(t -> t.types().contains("PRIVACY_REQUEST_DUE_SOON"))
                        .findFirst()
                        .orElseThrow();
        assertThat(todo.countTodo(com.yuanyuan.common.todo.TodoScope.OPS, 1L, List.of())
                        .get("PRIVACY_REQUEST_DUE_SOON"))
                .isGreaterThanOrEqualTo(1L);
        Object privacyJobs = job("com.yuanyuan.user.application.PrivacyJobs");
        invoke(privacyJobs, "remindDue");
        invoke(privacyJobs, "remindDue");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.to(ops).stream()
                                .filter(m -> m.subject().contains(no))
                                .count())
                        .isEqualTo(1));
        // 延期清空提醒标记；新的截止临近时再提醒一次
        privacyAdmin.extend(no, 10, "Need documents", 1L);
        jdbc.sql(
                        "UPDATE privacy_request SET extended_due_at = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 2 DAY) WHERE request_no = ?")
                .param(no)
                .update();
        invoke(privacyJobs, "remindDue");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(mail.to(ops).stream()
                                .filter(m -> m.subject().contains(no))
                                .count())
                        .isEqualTo(2));

        // 用户留存：过期验证码、过期设备记录（法律保留的账号跳过）、被取代 4 年以上的同意证据
        long held = 930_001L;
        long free = 930_002L;
        privacyAdmin.createHold("USER", String.valueOf(held), "Audit", 1L);
        LocalDateTime old = LocalDateTime.now(ZoneOffset.UTC).minusYears(2);
        for (long u : List.of(held, free)) {
            jdbc.sql(
                            "INSERT INTO auth_session (id, account_type, account_id, session_id_hash, revoke_token_hash, expires_at,"
                                    + " created_at) VALUES (?, 'BUYER', ?, ?, ?, ?, ?)")
                    .params(940_000L + u, u, "s".repeat(63) + (u % 10), "r".repeat(63) + (u % 10), old, old)
                    .update();
        }
        jdbc.sql(
                        "INSERT INTO otp_challenge (id, target_hash, code_hash, expires_at, created_at) VALUES (950001, ?, 'x', ?, ?)")
                .params("t".repeat(64), old, old)
                .update();
        LocalDateTime veryOld = LocalDateTime.now(ZoneOffset.UTC).minusYears(5);
        jdbc.sql(
                        "INSERT INTO consent_record (id, subject_type, subject_id, purpose, status, source, text_version, created_at)"
                                + " VALUES (960001, 'VISITOR', 'v-retention-1', 'ANALYTICS', 'GRANTED', 'BANNER', 'v1', ?),"
                                + " (960002, 'VISITOR', 'v-retention-1', 'ANALYTICS', 'DENIED', 'BANNER', 'v1', ?)")
                .params(veryOld, veryOld.plusMonths(1))
                .update();
        invoke(privacyJobs, "purge");
        assertThat(jdbc.sql("SELECT account_id FROM auth_session WHERE id IN (?, ?)")
                        .params(940_000L + held, 940_000L + free)
                        .query(Long.class)
                        .list())
                .containsExactly(held);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM otp_challenge WHERE id = 950001")
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT id FROM consent_record WHERE subject_id = 'v-retention-1'")
                        .query(Long.class)
                        .list())
                .as("只删被取代的旧证据，最新一条保留")
                .containsExactly(960002L);

        // 客服工单结案 2 年后匿名化（工单法律保留跳过）
        String c1 = guestContacts
                .submit(new GuestContactApi.GuestContactCommand(
                        "ret-1-" + uid, "ret1@example.test", null, "CONTACT", null, "Old question", "OLD-BODY"))
                .caseNo();
        String c2 = guestContacts
                .submit(new GuestContactApi.GuestContactCommand(
                        "ret-2-" + uid, "ret2@example.test", null, "CONTACT", null, "Held question", "HELD-BODY"))
                .caseNo();
        jdbc.sql("UPDATE cs_case SET status = 'CLOSED', resolved_at = ? WHERE case_no IN (?, ?)")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusYears(3), c1, c2)
                .update();
        jdbc.sql("UPDATE cs_case SET legal_hold = 1 WHERE case_no = ?")
                .param(c2)
                .update();
        invoke(job("com.yuanyuan.cs.application.CsRetentionJob"), "run");
        assertThat(jdbc.sql("SELECT subject FROM cs_case WHERE case_no = ?")
                        .param(c1)
                        .query(String.class)
                        .single())
                .isEqualTo("[removed at customer request]");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cs_contact WHERE case_no = ?")
                        .param(c1)
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT subject FROM cs_case WHERE case_no = ?")
                        .param(c2)
                        .query(String.class)
                        .single())
                .isEqualTo("Held question");

        // 站内信 180 天
        jdbc.sql(
                        "INSERT INTO inbox_message (id, message_no, recipient_type, recipient_id, category, title, body, created_at)"
                                + " VALUES (970001, 'MOLD1', 'BUYER', ?, 'TRANSACTIONAL', 't', 'b', ?)")
                .params(uid, LocalDateTime.now(ZoneOffset.UTC).minusDays(200))
                .update();
        invoke(job("com.yuanyuan.notification.application.NotificationRetentionJob"), "purge");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbox_message WHERE id = 970001")
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    String tasksOf(String requestNo) {
        return jdbc.sql("SELECT GROUP_CONCAT(CONCAT(module, ':', action, ':', status, ':', IFNULL(last_error, '')))"
                        + " FROM privacy_task WHERE request_no = ?")
                .param(requestNo)
                .query(String.class)
                .single();
    }

    String status(String requestNo) {
        return jdbc.sql("SELECT status FROM privacy_request WHERE request_no = ?")
                .param(requestNo)
                .query(String.class)
                .single();
    }

    String email(long uid) {
        return jdbc.sql("SELECT email FROM `user` WHERE id = ?")
                .param(uid)
                .query(String.class)
                .single();
    }
}
