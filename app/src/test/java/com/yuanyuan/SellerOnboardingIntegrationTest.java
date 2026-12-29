package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.AccountFlowIntegrationTest.CapturingEmailSender;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 商家入驻走真实 HTTP（iteration-5 #1065）：邀请、验证码登录、填资料、审核、员工管理，以及停用、暂停立即生效和商家之间的隔离。 */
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
class SellerOnboardingIntegrationTest {

    static final GenericContainer<?> MINIO = SharedContainers.minio();

    static {
        MINIO.start();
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

    final JsonMapper json = JsonMapper.builder().build();
    Browser admin;

    @BeforeAll
    void loginAdmin() throws Exception {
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
    }

    @Test
    void sellerIsInvitedSubmitsGetsReviewedAndOpensTheShop() throws Exception {
        String email = email("owner");
        String id = invite("Acme Goods", email);
        OutboundMessage invite = mail.last(email, "Acme Goods");
        assertThat(invite.textBody()).contains("https://seller.example.test");

        Browser owner = login(email.toUpperCase());
        JsonNode session = ok(owner.get(SELLER + "/auth/session"));
        assertThat(session.get("sellerId").asString()).isEqualTo(id);
        assertThat(session.get("sellerStatus").asString()).isEqualTo("ONBOARDING");
        // 审核通过前只能填资料
        assertThat(session.get("permissions").toString()).isEqualTo("[\"seller:profile\"]");
        error(owner.get(SELLER + "/staff"), 403, "COMMON_FORBIDDEN");
        assertThat(ok(owner.get(SELLER + "/onboarding")).get("application").isNull())
                .isTrue();

        Map<String, Object> profile = profile(owner, "Acme Shop");
        JsonNode bad = error(
                owner.send("POST", SELLER + "/onboarding", with(profile, "registrationNo", "nope")),
                400,
                "MERCHANT_APPLICATION_INVALID");
        assertThat(bad.at("/details/field").asString()).isEqualTo("registrationNo");
        JsonNode submitted = ok(owner.send("POST", SELLER + "/onboarding", profile));
        assertThat(submitted.at("/profile/payout/accountNo").asString()).isEqualTo("****6789");
        error(owner.send("POST", SELLER + "/onboarding", profile), 409, "MERCHANT_APPLICATION_PENDING");

        // 库里没有收款账号与电话的明文
        byte[] stored = jdbc.sql("SELECT profile_enc FROM seller_application WHERE seller_id = :s")
                .param("s", id)
                .query(byte[].class)
                .single();
        assertThat(new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("123456789", "415");

        // 退回要写原因，商家看得到
        String first = submitted.get("applicationId").asString();
        assertThat(ok(admin.get(ADMIN + "?pendingOnly=true")).toString()).contains(id);
        error(review(first, false, ""), 400, "COMMON_INVALID_ARGUMENT");
        ok(review(first, false, "Please upload a clearer license"));
        assertThat(mail.last(email, "Changes requested").textBody()).contains("clearer license");
        assertThat(ok(owner.get(SELLER + "/onboarding"))
                        .at("/application/reviewNote")
                        .asString())
                .contains("clearer license");

        // 账号原样（打码）交回来表示不改
        Map<String, Object> again = with(
                profile,
                "payout",
                Map.of(
                        "accountHolder",
                        "Acme LLC",
                        "bankName",
                        "Test Bank",
                        "bankCode",
                        "110000000",
                        "accountNo",
                        "****6789"));
        String second = ok(owner.send("POST", SELLER + "/onboarding", again))
                .get("applicationId")
                .asString();
        assertThat(ok(admin.send("POST", ADMIN + "/applications/" + second + "/payout", Map.of()))
                        .get("accountNo")
                        .asString())
                .isEqualTo("123456789");
        JsonNode approved = ok(review(second, true, null));
        assertThat(approved.at("/seller/status").asString()).isEqualTo("ACTIVE");
        assertThat(approved.at("/seller/name").asString()).isEqualTo("Acme Shop");
        error(review(second, true, null), 409, "MERCHANT_APPLICATION_REVIEWED");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM shop WHERE id = :s AND seller_id = :s AND name = 'Acme Shop' AND status = 'OPEN'")
                        .param("s", id)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        // 不用重新登录，权限立即放开
        assertThat(ok(owner.get(SELLER + "/auth/session")).get("permissions").toString())
                .contains("seller:product", "seller:settlement");

        // 改资料再审一次，店铺跟着改，不会多开一家店
        String change = ok(owner.send("POST", SELLER + "/onboarding", with(again, "shopName", "Acme Two")))
                .get("applicationId")
                .asString();
        ok(review(change, true, null));
        assertThat(jdbc.sql("SELECT name FROM shop WHERE seller_id = :s")
                        .param("s", id)
                        .query(String.class)
                        .list())
                .containsExactly("Acme Two");
        assertThat(ok(admin.send("POST", ADMIN + "/" + id + "/payout", Map.of()))
                        .get("accountNo")
                        .asString())
                .isEqualTo("123456789");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'merchant:payout:reveal'")
                        .query(Integer.class)
                        .single())
                .isGreaterThanOrEqualTo(2);
    }

    @Test
    void staffChangesAndSuspensionTakeEffectOnTheNextRequest() throws Exception {
        String ownerEmail = email("boss");
        String id = activeSeller("Beta", ownerEmail);
        Browser owner = login(ownerEmail);
        String clerkEmail = email("clerk");
        JsonNode clerk = ok(
                owner.send("POST", SELLER + "/staff", Map.of("email", clerkEmail, "name", "Clerk", "role", "PRODUCT")));
        error(
                owner.send("POST", SELLER + "/staff", Map.of("email", clerkEmail, "name", "Dup", "role", "SERVICE")),
                409,
                "MERCHANT_EMAIL_TAKEN");
        Browser clerkBrowser = login(clerkEmail);
        assertThat(permissions(clerkBrowser)).isEqualTo("[\"seller:product\"]");
        error(clerkBrowser.get(SELLER + "/staff"), 403, "COMMON_FORBIDDEN");
        error(clerkBrowser.get(SELLER + "/onboarding"), 403, "COMMON_FORBIDDEN");

        String clerkPath = SELLER + "/staff/" + clerk.get("staffId").asString();
        JsonNode moved = ok(owner.send("PUT", clerkPath, staff("Clerk", "WAREHOUSE", true, 0)));
        assertThat(permissions(clerkBrowser)).isEqualTo("[\"seller:order:read\",\"seller:order:ship\"]");
        error(owner.send("PUT", clerkPath, staff("Clerk", "WAREHOUSE", true, 0)), 409, "COMMON_CONFLICT");

        // 停用：旧会话失效，恢复后也不能复活，验证码也登不进来
        int version = moved.get("version").asInt();
        ok(owner.send("PUT", clerkPath, staff("Clerk", "WAREHOUSE", false, version)));
        error(clerkBrowser.get(SELLER + "/auth/session"), 401, "COMMON_UNAUTHENTICATED");
        error(tryLogin(new Browser(), clerkEmail), 403, "MERCHANT_NO_ACCOUNT");
        ok(owner.send("PUT", clerkPath, staff("Clerk", "WAREHOUSE", true, version + 1)));
        error(clerkBrowser.get(SELLER + "/auth/session"), 401, "COMMON_UNAUTHENTICATED");

        String self = ok(owner.get(SELLER + "/auth/session")).get("staffId").asString();
        error(
                owner.send("PUT", SELLER + "/staff/" + self, staff("Boss", "OWNER", false, 0)),
                409,
                "MERCHANT_STAFF_SELF");

        // 暂停：不能动商品，仍能处理订单与结算；只有未通过审核的才能关闭
        error(status(id, "CLOSED"), 409, "MERCHANT_SELLER_STATE");
        ok(status(id, "SUSPENDED"));
        assertThat(permissions(owner))
                .doesNotContain("seller:product")
                .contains("seller:order:ship", "seller:settlement");
        ok(status(id, "ACTIVE"));
        assertThat(permissions(owner)).contains("seller:product");
    }

    @Test
    void sellersCannotReachEachOtherOrTheOtherAreas() throws Exception {
        String aEmail = email("a");
        String bEmail = email("b");
        String a = activeSeller("Seller A", aEmail);
        activeSeller("Seller B", bEmail);
        Browser ownerA = login(aEmail);
        Browser ownerB = login(bEmail);
        String staffA = ok(ownerA.get(SELLER + "/auth/session")).get("staffId").asString();
        error(
                ownerB.send("PUT", SELLER + "/staff/" + staffA, staff("x", "SERVICE", true, 0)),
                404,
                "MERCHANT_STAFF_NOT_FOUND");
        String keyA = ok(ownerA.get(SELLER + "/onboarding"))
                .at("/application/profile/documents/0/key")
                .asString();
        assertThat(keyA).startsWith("seller-docs/" + a + "/");
        error(ownerB.get(SELLER + "/onboarding/documents?key=" + keyA), 404, "COMMON_NOT_FOUND");
        Map<String, Object> stolen = with(
                profile(ownerB, "Seller B"),
                "documents",
                List.of(Map.of("type", "BUSINESS_LICENSE", "key", keyA, "fileName", "a.pdf")));
        error(ownerB.send("POST", SELLER + "/onboarding", stolen), 400, "MERCHANT_APPLICATION_INVALID");
        // 签名地址能打开，去掉签名打不开
        String url = ok(ownerA.get(SELLER + "/onboarding/documents?key=" + keyA))
                .get("url")
                .asString();
        assertThat(ownerA.fetch(url)).isEqualTo(200);
        assertThat(ownerA.fetch(url.substring(0, url.indexOf('?')))).isEqualTo(403);

        // 三个区域的会话互不相通
        error(ownerA.get(ADMIN), 401, "COMMON_UNAUTHENTICATED");
        error(admin.get(SELLER + "/staff"), 401, "COMMON_UNAUTHENTICATED");
        error(new Browser().get(SELLER + "/auth/session"), 401, "COMMON_UNAUTHENTICATED");
    }

    @Test
    void cancelledInvitationFreesTheEmailAndUnknownEmailsLookTheSame() throws Exception {
        String email = email("cancel");
        String id = invite("Gone", email);
        error(admin.send("POST", ADMIN, inviteBody("Again", email)), 409, "MERCHANT_EMAIL_TAKEN");
        ok(status(id, "CLOSED"));
        String again = invite("Again", email);
        assertThat(again).isNotEqualTo(id);
        // 没登记的邮箱照样发码，只有输对验证码的本人知道没有账号
        error(tryLogin(new Browser(), email("nobody")), 403, "MERCHANT_NO_ACCOUNT");
        // 自营商家不在这里管理
        error(admin.get(ADMIN + "/1"), 404, "COMMON_NOT_FOUND");
        error(
                admin.send(
                        "POST",
                        ADMIN,
                        Map.of(
                                "sellerName",
                                "x",
                                "cooperationMode",
                                "SELF",
                                "ownerEmail",
                                email("self"),
                                "ownerName",
                                "x")),
                400,
                "COMMON_INVALID_ARGUMENT");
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
        String challenge = ok(b.send("POST", SELLER + "/auth/code", Map.of("email", email)))
                .get("challengeId")
                .asString();
        Matcher code = Pattern.compile("\\d{6}")
                .matcher(mail.last(email.toLowerCase(), "verification code").subject());
        assertThat(code.find()).isTrue();
        return b.send(
                "POST", SELLER + "/auth/login", Map.of("challengeId", challenge, "email", email, "code", code.group()));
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
        p.put("returnAddress", address);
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
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    JsonNode error(HttpResponse<String> r, int status, String code) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
        JsonNode n = json.readTree(r.body());
        assertThat(n.get("code").asString()).isEqualTo(code);
        return n;
    }

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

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
            if (xsrf() == null) {
                get(SELLER + "/auth/session");
            }
            return http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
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
