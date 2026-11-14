package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 迭代 4 渗透自查的回归测试（docs/security/iteration-4-selfcheck.md；MySQL + Redis + Mailpit，真实 HTTP）。本类把三个 webhook 渠道与客服工具侧栏的
 * 密钥都配置为空，验证“未配置即拒绝”（fail closed）；签名错误、过期时间戳与同事件重放在配置了密钥的 PaymentFlow / FulfillmentFlow / CsFlow 测试中覆盖。
 *
 * <ol>
 *   <li>空密钥：/webhooks/stripe、/webhooks/logistics/easypost、/webhooks/support/stub 用空密钥自签一律 400；工具侧栏 401；不落收件箱
 *   <li>接口响应安全头（S-04）：nosniff、X-Frame-Options、frame-ancestors、Referrer-Policy；HTTPS（X-Forwarded-Proto）时 HSTS
 *   <li>CSRF：豁免只精确匹配工具侧栏与 CSP 上报路径，其他非安全方法缺 X-XSRF-TOKEN 一律 403
 *   <li>管理员 TOTP：同一验证码不能重放；会话 Cookie 登录时轮换（会话固定）；连续失败后限流 429（正确凭据也拒绝）
 *   <li>越权（IDOR）：买家 B 访问买家 A 的地址、服务单、订单、售后一律 404 / 拒绝，不泄露存在性；买家会话访问后台 401
 *   <li>日志无 PII 抽查：以上过程的应用日志不含测试用的邮箱、电话、街道地址明文
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.channel.stripe.webhook-secret=",
            "shop.channel.easypost.webhook-secret=",
            "shop.channel.support.stub.secret="
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@ExtendWith(OutputCaptureExtension.class)
class SecuritySelfCheckIntegrationTest {

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.31.6")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/livez").forPort(8025));

    @DynamicPropertySource
    static void externals(DynamicPropertyRegistry r) {
        MAILPIT.start();
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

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
    }

    @LocalServerPort
    int port;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);

    // ---------------------------------------------------------------- 1. webhook 空密钥

    @Test
    @Order(1)
    void webhooksWithBlankSecretsAreRejected() throws Exception {
        long ts = Instant.now().getEpochSecond();
        String stripe = "{\"id\":\"evt_sec_" + tag + "\",\"type\":\"payment_intent.succeeded\",\"created\":" + ts
                + ",\"data\":{\"object\":{\"id\":\"pi_x\",\"amount\":100,\"amount_received\":100,\"currency\":\"usd\"}}}";
        // 攻击者在密钥为空时用空串 HMAC 伪造签名
        HttpResponse<String> s = post(
                "/webhooks/stripe",
                stripe,
                List.of("Stripe-Signature", "t=" + ts + ",v1=" + hmac("", ts + "." + stripe)));
        assertThat(s.statusCode()).as(s.body()).isEqualTo(400);
        assertThat(s.body()).contains("CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID");

        String easypost = "{\"id\":\"evt_ep_" + tag + "\",\"object\":\"Event\",\"description\":\"tracker.updated\","
                + "\"result\":{\"object\":\"Tracker\",\"tracking_code\":\"EZ1\",\"status\":\"delivered\"}}";
        HttpResponse<String> e = post(
                "/webhooks/logistics/easypost",
                easypost,
                List.of(
                        "X-Hmac-Signature",
                        "hmac-sha256-hex=" + hmac(Normalizer.normalize("", Normalizer.Form.NFKD), easypost)));
        assertThat(e.statusCode()).as(e.body()).isEqualTo(400);
        assertThat(e.body()).contains("CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID");

        String support = "{\"id\":\"sev_" + tag + "\",\"type\":\"ticket.created\"}";
        List<String> supportHeaders =
                List.of("X-Support-Timestamp", String.valueOf(ts), "X-Support-Signature", hmac("", ts + "." + support));
        HttpResponse<String> c = post("/webhooks/support/stub", support, supportHeaders);
        assertThat(c.statusCode()).as(c.body()).isEqualTo(400);
        assertThat(c.body()).contains("CHANNEL_OPEN_SIGNATURE_INVALID");

        // CSRF 豁免的客服工具侧栏：同样只接受合法签名（空密钥一律拒绝）
        String sidebar = "{\"buyerToken\":\"x\"}";
        HttpResponse<String> sb = post(
                "/api/admin/v1/cs/tool-sidebar/stub",
                sidebar,
                List.of(
                        "X-Support-Timestamp",
                        String.valueOf(ts),
                        "X-Support-Signature",
                        hmac("", ts + "." + sidebar)));
        assertThat(sb.statusCode()).as(sb.body()).isEqualTo(401);

        // 未知渠道
        assertThat(post("/webhooks/logistics/unknown", "{}", List.of()).statusCode())
                .isBetween(400, 404);
    }

    // ---------------------------------------------------------------- 2. 安全响应头

    @Test
    @Order(2)
    void apiResponsesCarrySecurityHeaders() throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                                .header("X-Forwarded-Proto", "https")
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(r.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(r.headers().firstValue("X-Frame-Options")).hasValue("DENY");
        assertThat(r.headers().firstValue("Content-Security-Policy"))
                .hasValueSatisfying(v -> assertThat(v).contains("frame-ancestors 'none'"));
        assertThat(r.headers().firstValue("Referrer-Policy")).hasValue("no-referrer");
        assertThat(r.headers().firstValue("Strict-Transport-Security")).isPresent();
        // 错误响应（webhook 400）同样带上
        HttpResponse<String> err = post("/webhooks/stripe", "{}", List.of());
        assertThat(err.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        // 后台未登录：401 且不泄露服务端信息
        HttpResponse<String> adm = new Browser().get("/api/admin/v1/orders");
        assertThat(adm.statusCode()).isEqualTo(401);
        assertThat(adm.headers().firstValue("X-Frame-Options")).hasValue("DENY");
        assertThat(adm.body()).doesNotContain("Exception").doesNotContain("at com.");
    }

    // ---------------------------------------------------------------- 3. CSRF

    @Test
    @Order(3)
    void csrfExemptionIsExact() throws Exception {
        Browser b = new Browser();
        b.get("/api/admin/v1/session");
        for (String path : new String[] {
            "/api/admin/v1/cs/tool-sidebar/stub/extra",
            "/api/admin/v1/cs/tool-sidebar/stub%2F..%2F..%2Fsystem%2Faccounts",
            "/api/admin/v1/system/accounts",
            "/api/buyer/v1/addresses"
        }) {
            HttpResponse<String> r = b.send("POST", path, "{}", false);
            assertThat(r.statusCode()).as(path + " → " + r.body()).isIn(400, 403);
        }

        // CSP 违规上报：浏览器按 report-uri 自动 POST，不带 Cookie 与令牌头（UAT 复核：原先被 CSRF 拒绝，指标恒为 0）
        HttpClient bare = HttpClient.newHttpClient();
        HttpResponse<String> csp = bare.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/buyer/v1/csp-reports"))
                        .header("Content-Type", "application/csp-report")
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        "{\"csp-report\":{\"violated-directive\":\"img-src\",\"blocked-uri\":\"https://x.example/a.png\"}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(csp.statusCode()).as(csp.body()).isEqualTo(204);
        HttpResponse<String> near = bare.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/buyer/v1/csp-reports/x"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(near.statusCode()).as(near.body()).isEqualTo(403);
    }

    // ---------------------------------------------------------------- 4. 管理员 TOTP

    @Test
    @Order(4)
    void adminTotpReplaySessionFixationAndBruteForce() throws Exception {
        Browser admin = new Browser();
        // 会话固定：攻击者预置的会话 Cookie 在登录后必须被替换
        HttpCookie planted = new HttpCookie("SHOP_ADMIN_SID", "attacker-fixed-session-id");
        planted.setPath("/");
        planted.setVersion(0);
        admin.cookies.getCookieStore().add(URI.create("http://localhost:" + port), planted);
        JsonNode first = json.readTree(admin.post(
                        "/api/admin/v1/auth/login",
                        "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}")
                .body());
        String secret = first.get("totpSecret").asString();
        String code = AccountFlowIntegrationTest.totp(secret, 0);
        HttpResponse<String> enrolled = admin.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\"" + code + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        List<String> sids = admin.cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("SHOP_ADMIN_SID"))
                .map(HttpCookie::getValue)
                .filter(v -> !v.equals("attacker-fixed-session-id"))
                .toList();
        assertThat(sids).as("登录后签发新的会话 id").hasSize(1);
        String firstSid = sids.getFirst();
        // 预置的会话 id 没有被认证（服务端不采用客户端提供的未知会话 id）
        HttpResponse<String> fixed = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri("/api/admin/v1/session"))
                                .header("Cookie", "SHOP_ADMIN_SID=attacker-fixed-session-id")
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(fixed.statusCode()).isEqualTo(401);
        assertThat(admin.get("/api/admin/v1/session").statusCode()).isEqualTo(200);
        // 注册令牌一次性
        assertThat(new Browser()
                        .post(
                                "/api/admin/v1/auth/mfa/enroll",
                                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\"" + code
                                        + "\"}")
                        .statusCode())
                .isIn(400, 401, 422);

        // 重放：同一个验证码（同一步长）不能再次登录
        Browser replay = new Browser();
        HttpResponse<String> again = replay.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\",\"totp\":\"" + code + "\"}");
        assertThat(again.statusCode()).as(again.body()).isEqualTo(401);
        assertThat(again.body()).contains("AUTH_LOGIN_FAILED");

        // 下一步长的码可以登录，且每次登录都换新的会话 id
        Browser second = new Browser();
        HttpResponse<String> ok = second.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(secret, 1) + "\"}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(second.cookie("SHOP_ADMIN_SID")).isNotNull().isNotEqualTo(firstSid);

        // 暴力尝试：同一邮箱 15 分钟内超过 10 次即 429，之后正确凭据也被拒绝
        int status = 0;
        for (int i = 0; i < 12 && status != 429; i++) {
            status = new Browser()
                    .post(
                            "/api/admin/v1/auth/login",
                            "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\",\"totp\":\""
                                    + String.format("%06d", i) + "\"}")
                    .statusCode();
            assertThat(status).isIn(401, 429);
        }
        assertThat(status).isEqualTo(429);
        HttpResponse<String> blocked = new Browser()
                .post(
                        "/api/admin/v1/auth/login",
                        "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\",\"totp\":\""
                                + AccountFlowIntegrationTest.totp(secret, 1) + "\"}");
        assertThat(blocked.statusCode()).isEqualTo(429);
    }

    // ---------------------------------------------------------------- 5. 越权 + 6. 日志 PII

    @Test
    @Order(5)
    void buyersCannotReachOtherBuyersResourcesAndLogsHaveNoPii(CapturedOutput output) throws Exception {
        String emailA = "sec.a." + tag + "@example.test";
        String emailB = "sec.b." + tag + "@example.test";
        String street = tag + " Secret Lane";
        String phone = "+1303555" + (1000 + Math.abs(tag.hashCode() % 8999));
        Browser a = new Browser();
        login(a, emailA);
        HttpResponse<String> addr = a.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Alice Private\",\"phone\":\"" + phone + "\",\"country\":\"US\","
                        + "\"region\":\"CO\",\"city\":\"Denver\",\"line1\":\"" + street
                        + "\",\"postalCode\":\"80202\"},"
                        + "\"verified\":false}");
        assertThat(addr.statusCode()).as(addr.body()).isEqualTo(201);
        String addressId = json.readTree(addr.body()).get("id").asString();
        HttpResponse<String> kase = a.post(
                "/api/buyer/v1/cs/cases",
                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"subType\":\"OTHER\",\"subject\":\"Private\","
                        + "\"content\":\"call me at " + phone + "\"}");
        assertThat(kase.statusCode()).as(kase.body()).isBetween(200, 201);
        String caseNo = json.readTree(kase.body()).get("caseNo").asString();

        Browser b = new Browser();
        login(b, emailB);
        // 地址：读不到、改不了、删不了
        assertThat(json.readTree(b.get("/api/buyer/v1/addresses").body()).toString())
                .doesNotContain(addressId);
        assertThat(b.send(
                                "PUT",
                                "/api/buyer/v1/addresses/" + addressId,
                                "{\"address\":{\"receiverName\":\"X\",\"phone\":\"+13035550000\",\"country\":\"US\","
                                        + "\"region\":\"CO\",\"city\":\"Denver\",\"line1\":\"1 X St\",\"postalCode\":\"80202\"},"
                                        + "\"version\":0}",
                                true)
                        .statusCode())
                .isIn(404, 409);
        assertThat(b.send("DELETE", "/api/buyer/v1/addresses/" + addressId, null, true)
                        .statusCode())
                .isIn(404, 204);
        assertThat(json.readTree(a.get("/api/buyer/v1/addresses").body()).toString())
                .contains(addressId);
        // 服务单
        assertThat(b.get("/api/buyer/v1/cs/cases/" + caseNo).statusCode()).isEqualTo(404);
        assertThat(b.post(
                                "/api/buyer/v1/cs/cases/" + caseNo + "/replies",
                                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"content\":\"hi\"}")
                        .statusCode())
                .isEqualTo(404);
        assertThat(a.get("/api/buyer/v1/cs/cases/" + caseNo).statusCode()).isEqualTo(200);
        // 订单与售后：他人或不存在的单号统一 404（不区分“无权”与“不存在”）
        assertThat(b.get("/api/buyer/v1/orders/S" + tag + "0001").statusCode()).isEqualTo(404);
        assertThat(b.get("/api/buyer/v1/aftersales/AS" + tag + "0001").statusCode())
                .isEqualTo(404);
        // 买家会话访问后台：401（员工与买家 Cookie 互不通用）
        assertThat(b.get("/api/admin/v1/orders").statusCode()).isEqualTo(401);
        // 未登录访问买家私有接口：401
        assertThat(new Browser().get("/api/buyer/v1/addresses").statusCode()).isEqualTo(401);

        // 日志抽查：邮箱、电话、街道地址不以明文出现
        String logs = output.getAll();
        assertThat(logs).isNotBlank();
        assertThat(logs)
                .doesNotContain(emailA)
                .doesNotContain(emailB)
                .doesNotContain(phone)
                .doesNotContain(street);
    }

    // ---------------------------------------------------------------- 工具

    static String hmac(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        // 空密钥时 JCE 不接受空 key：攻击者能算出的就是“空串补零”的 HMAC，这里用一个字节的 0 近似
        byte[] key = secret.isEmpty() ? new byte[] {0} : secret.getBytes(StandardCharsets.UTF_8);
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    HttpResponse<String> post(String path, String body, List<String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i + 1 < headers.size(); i += 2) {
            b.header(headers.get(i), headers.get(i + 1));
        }
        return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    void login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = json.readTree(sent.body()).get("challengeId").asString();
        String code = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> mails(email).stream()
                                .map(s -> {
                                    Matcher mm = Pattern.compile("(\\d{6})").matcher(s);
                                    return mm.find() ? mm.group(1) : null;
                                })
                                .filter(c -> c != null)
                                .findFirst()
                                .orElse(null),
                        c -> c != null);
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
    }

    List<String> mails(String to) throws Exception {
        String q = URLEncoder.encode("to:\"" + to + "\"", StandardCharsets.UTF_8);
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                                        + MAILPIT.getMappedPort(8025) + "/api/v1/search?query=" + q))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        List<String> out = new ArrayList<>();
        for (JsonNode m : json.readTree(r.body()).path("messages")) {
            out.add(m.get("Subject").asString());
        }
        return out;
    }

    /** 一个浏览器：独立 Cookie 存储，自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return send("GET", path, null, false);
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, true);
        }

        HttpResponse<String> send(String method, String path, String body, boolean withCsrf) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
                http.send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36")
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            if (withCsrf) {
                b.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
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
