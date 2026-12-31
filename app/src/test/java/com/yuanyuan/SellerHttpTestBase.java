package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.AccountFlowIntegrationTest.CapturingEmailSender;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.storage.S3ObjectStorage;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 商家端集成测试的公共部分：起应用、邀请并审核商家、验证码登录。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.messaging.routes.email=capture",
            "shop.seller.base-url=https://seller.example.test"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(SellerHttpTestBase.Infra.class)
abstract class SellerHttpTestBase {

    static final GenericContainer<?> MINIO = SharedContainers.minio();

    static final GenericContainer<?> STRIPE_MOCK = SharedContainers.stripeMock();

    static {
        MINIO.start();
        STRIPE_MOCK.start();
    }

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry r) {
        String endpoint = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
        r.add("shop.storage.s3.endpoint", () -> endpoint);
        r.add("shop.storage.s3.public-endpoint", () -> endpoint);
        r.add("shop.storage.s3.access-key", () -> "minio-test");
        r.add("shop.storage.s3.secret-key", () -> "minio-test-secret");
        r.add("shop.storage.s3.bucket", () -> "seller-test");
        r.add("shop.storage.s3.auto-create-bucket", () -> "true");
        r.add(
                "shop.channel.stripe.base-url",
                () -> "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111));
        r.add("shop.channel.stripe.api-key", () -> "sk_test_123");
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
        ChannelPaymentOverrides channelOverrides(@Qualifier("channelPaymentService") ChannelPaymentApi real) {
            return new ChannelPaymentOverrides(real);
        }

        @Bean
        CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }

    static final String ADMIN = "/api/admin/v1/merchant/sellers";
    static final String SELLER = "/api/seller/v1";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CapturingEmailSender mail;

    @Autowired
    ChannelPaymentOverrides channels;

    @Autowired
    ObjectStorage storage;

    final JsonMapper json = JsonMapper.builder().build();
    static final Map<Integer, CookieManager> ADMIN_SESSIONS = new ConcurrentHashMap<>();

    Browser admin;

    /** 桶由启动线程异步创建，第一次上传可能早于建桶完成；先确认桶可用再开始。 */
    @BeforeAll
    void bucketReady() {
        await().atMost(Duration.ofSeconds(30)).until(((S3ObjectStorage) storage)::ensureBucket);
    }

    @BeforeAll
    void loginAdmin() throws Exception {
        // 几个测试类共用一个应用：管理员首次登录要绑定二次验证，只做一次
        CookieManager signedIn = ADMIN_SESSIONS.get(port);
        if (signedIn != null) {
            admin = new Browser(signedIn);
            return;
        }
        admin = new Browser();
        JsonNode first = ok(admin.send(
                "POST",
                "/api/admin/v1/auth/login",
                Map.of("email", "admin@example.test", "password", "Test-Admin-Password-1")));
        ok(admin.send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                Map.of(
                        "enrollToken",
                        first.get("enrollToken").asString(),
                        "totp",
                        AccountFlowIntegrationTest.totp(first.get("totpSecret").asString(), 0))));
        ADMIN_SESSIONS.put(port, admin.cookies);
    }

    // ---- 步骤 ----

    static String email(String name) {
        return name + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
    }

    static Map<String, Object> inviteBody(String name, String email) {
        return Map.of("sellerName", name, "cooperationMode", "CONSIGNMENT", "ownerEmail", email, "ownerName", "Owner");
    }

    String invite(String name, String email) throws Exception {
        String id = ok(admin.send("POST", ADMIN, inviteBody(name, email)))
                .at("/seller/sellerId")
                .asString();
        await().atMost(Duration.ofSeconds(10))
                .until(() -> mail.sent.stream()
                        .anyMatch(m -> m.to().equals(email) && m.subject().contains(name)));
        return id;
    }

    String activeSeller(String name, String email) throws Exception {
        String id = invite(name, email);
        Browser owner = login(email);
        String application = ok(owner.send("POST", SELLER + "/onboarding", profile(owner, name)))
                .get("applicationId")
                .asString();
        ok(review(application, true, null));
        return id;
    }

    /** 同一邮箱有 60 秒冷却；验证码用掉后冷却随之解除。 */
    HttpResponse<String> tryLogin(Browser b, String email) throws Exception {
        long before = codeMails(email);
        String challenge = ok(b.send("POST", SELLER + "/auth/code", Map.of("email", email)))
                .get("challengeId")
                .asString();
        // 邮件在后台发出
        await().atMost(Duration.ofSeconds(10)).until(() -> codeMails(email) > before);
        Matcher code = Pattern.compile("\\d{6}")
                .matcher(mail.last(email.toLowerCase(), "verification code").subject());
        assertThat(code.find()).isTrue();
        return b.send(
                "POST", SELLER + "/auth/login", Map.of("challengeId", challenge, "email", email, "code", code.group()));
    }

    /** 应答与有账号时一样，但没有邮件发出。 */
    void noCodeMailed(String email) throws Exception {
        long before = codeMails(email);
        JsonNode r = ok(new Browser().send("POST", SELLER + "/auth/code", Map.of("email", email)));
        assertThat(r.get("challengeId").asString()).matches("\\d+");
        assertThat(r.get("cooldownSeconds").asInt()).isEqualTo(60);
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3)).until(() -> codeMails(email) == before);
    }

    long codeMails(String email) {
        return mail.sent.stream()
                .filter(m -> m.to().equals(email.toLowerCase()) && m.subject().contains("verification code"))
                .count();
    }

    Browser login(String email) throws Exception {
        Browser b = new Browser();
        ok(tryLogin(b, email));
        return b;
    }

    HttpResponse<String> review(String application, boolean approved, String note) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("approved", approved);
        body.put("note", note);
        return admin.send("POST", ADMIN + "/applications/" + application + "/review", body);
    }

    HttpResponse<String> status(String id, String status) throws Exception {
        return admin.send("POST", ADMIN + "/" + id + "/status", Map.of("status", status, "reason", "test"));
    }

    String permissions(Browser b) throws Exception {
        return ok(b.get(SELLER + "/auth/session")).get("permissions").toString();
    }

    static Map<String, Object> staff(String name, String role, boolean enabled, int version) {
        return Map.of("name", name, "role", role, "enabled", enabled, "expectedVersion", version);
    }

    static Map<String, Object> with(Map<String, Object> base, String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>(base);
        m.put(key, value);
        return m;
    }

    static final String RETURN_LINE1 = "2 Return Rd";

    Map<String, Object> profile(Browser b, String shopName) throws Exception {
        byte[] file = "%PDF-1.4 test".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode ticket = ok(b.send(
                "POST",
                SELLER + "/onboarding/documents",
                Map.of("contentType", "application/pdf", "contentLength", file.length)));
        HttpResponse<String> put = b.http.send(
                HttpRequest.newBuilder(URI.create(ticket.get("url").asString()))
                        .header("Content-Type", "application/pdf")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(file))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(put.statusCode()).as(put.body()).isEqualTo(200);
        Map<String, Object> address = Map.of(
                "contactName", "Ann",
                "phone", "+1 415 555 0100",
                "line1", "1 Main St",
                "city", "San Francisco",
                "region", "CA",
                "postalCode", "94105",
                "country", "US");
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("businessType", "COMPANY");
        p.put("legalName", "Acme LLC");
        p.put("shopName", shopName);
        p.put("registrationNo", "12-3456789");
        p.put("categories", "Kitchen");
        p.put("contactName", "Ann");
        p.put("contactPhone", "+1 415 555 0100");
        p.put("businessAddress", address);
        Map<String, Object> returnAddress = new LinkedHashMap<>(address);
        returnAddress.put("line1", RETURN_LINE1);
        p.put("returnAddress", returnAddress);
        p.put(
                "payout",
                Map.of(
                        "accountHolder", "Acme LLC",
                        "bankName", "Test Bank",
                        "bankCode", "110000000",
                        "accountNo", "123456789"));
        p.put(
                "documents",
                List.of(Map.of(
                        "type", "BUSINESS_LICENSE", "key", ticket.get("key").asString(), "fileName", "license.pdf")));
        return p;
    }

    JsonNode ok(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
        return json.readTree(r.body());
    }

    JsonNode error(HttpResponse<String> r, int status, String code) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
        JsonNode n = json.readTree(r.body());
        assertThat(n.get("code").asString()).isEqualTo(code);
        return n;
    }

    class Browser {
        final CookieManager cookies;
        final HttpClient http;

        Browser() {
            this(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        }

        Browser(CookieManager cookies) {
            this.cookies = cookies;
            this.http = HttpClient.newBuilder().cookieHandler(cookies).build();
        }

        HttpResponse<String> get(String path) throws Exception {
            return http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        int fetch(String url) throws Exception {
            return http.send(
                            HttpRequest.newBuilder(URI.create(url)).GET().build(),
                            HttpResponse.BodyHandlers.discarding())
                    .statusCode();
        }

        HttpResponse<String> send(String method, String path, Map<String, Object> body) throws Exception {
            return send(method, path, body, UUID.randomUUID().toString());
        }

        HttpResponse<String> send(String method, String path, Map<String, Object> body, String key) throws Exception {
            if (xsrf() == null) {
                get(SELLER + "/auth/session");
            }
            return http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .header("Idempotency-Key", key)
                            .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }
    }
}
