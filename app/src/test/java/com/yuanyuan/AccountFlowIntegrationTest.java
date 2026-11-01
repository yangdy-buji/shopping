package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.messaging.api.EmailSender;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 账号与权限切片的端到端集成测试（真实 HTTP + Cookie，MySQL + Redis 容器）：
 * CSRF、邮箱验证码一步注册登录、限流、地址簿、新设备提醒与“不是我”链接、员工登录与 TOTP 绑定、默认拒绝、停用即下线。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class AccountFlowIntegrationTest {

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
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }

        @Bean
        @Primary
        CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }

    /** 替代 SMTP：记录发出的邮件，测试从中读取验证码与链接。 */
    static class CapturingEmailSender implements EmailSender {
        final List<EmailMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public EmailResult send(EmailMessage message) {
            sent.add(message);
            return new EmailResult("test", "<" + sent.size() + "@test>");
        }

        EmailMessage last(String to) {
            for (int i = sent.size() - 1; i >= 0; i--) {
                if (sent.get(i).to().equals(to)) {
                    return sent.get(i);
                }
            }
            throw new AssertionError("no email to " + to);
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    CapturingEmailSender mail;

    @Autowired
    JdbcClient jdbc;

    final JsonMapper json = JsonMapper.builder().build();

    /** 一个浏览器：独立 Cookie 存储，自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, true);
        }

        HttpResponse<String> send(String method, String path, String body, boolean withCsrf) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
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
                b.header("X-XSRF-TOKEN", xsrf());
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        URI uri(String path) {
            return URI.create(path.startsWith("http") ? path : "http://localhost:" + port + path);
        }
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    String loginBuyer(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = match(mail.last(email.toLowerCase()).subject(), "(\\d{6})");
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
    }

    @Test
    void buyerRegistersByEmailCodeManagesAddressesAndRevokesUnknownDevice() throws Exception {
        Browser phone = new Browser();
        String email = "Ann.Flow@Example.test";

        // CSRF：没有请求头的写请求被拒
        phone.get("/api/buyer/v1/auth/providers");
        assertThat(phone.send("POST", "/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}", false)
                        .statusCode())
                .isEqualTo(403);

        HttpResponse<String> sent = phone.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        // 60 秒冷却
        HttpResponse<String> again = phone.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(again.statusCode()).isEqualTo(429);
        assertThat(body(again).get("code").asString()).isEqualTo("AUTH_OTP_COOLDOWN");

        String code = match(mail.last("ann.flow@example.test").subject(), "(\\d{6})");
        HttpResponse<String> wrong = phone.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\""
                        + (code.equals("000000") ? "111111" : "000000") + "\"}");
        assertThat(wrong.statusCode()).as(wrong.body()).isEqualTo(422);
        assertThat(body(wrong).get("code").asString()).isEqualTo("AUTH_OTP_INVALID");
        HttpResponse<String> ok = phone.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code
                        + "\",\"marketingEmailOptIn\":false}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(body(ok).get("newlyRegistered").asBoolean()).isTrue();
        String userId = body(ok).get("userId").asString();
        assertThat(phone.cookies.getCookieStore().getCookies())
                .anyMatch(c -> c.getName().equals("SHOP_SID") && c.isHttpOnly());

        // 库中：邮箱小写、验证码只存哈希、三条同意记录、失败计次落库
        assertThat(jdbc.sql("SELECT email FROM `user` WHERE id = ?")
                        .param(Long.parseLong(userId))
                        .query(String.class)
                        .single())
                .isEqualTo("ann.flow@example.test");
        assertThat(jdbc.sql("SELECT attempts FROM otp_challenge WHERE id = ?")
                        .param(Long.parseLong(challengeId))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT code_hash FROM otp_challenge WHERE id = ?")
                        .param(Long.parseLong(challengeId))
                        .query(String.class)
                        .single())
                .doesNotContain(code);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM consent_record WHERE subject_id = ?")
                        .param(userId)
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);

        assertThat(phone.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);

        // 地址：先校验再保存；第一个地址自动设为默认
        String addr =
                "{\"receiverName\":\"Ann\",\"phone\":\"+14155550101\",\"country\":\"US\",\"region\":\"ca\",\"city\":\"San Francisco\",\"line1\":\"417 Montgomery Street\",\"postalCode\":\"94104\"}";
        HttpResponse<String> verify = phone.post("/api/buyer/v1/addresses/verify", addr);
        assertThat(verify.statusCode()).as(verify.body()).isEqualTo(200);
        assertThat(body(verify).get("deliverable").asBoolean()).isTrue();
        assertThat(body(verify).get("suggested").get("line1").asString()).isEqualTo("417 MONTGOMERY ST");
        HttpResponse<String> saved = phone.post(
                "/api/buyer/v1/addresses", "{\"address\":" + body(verify).get("suggested") + ",\"verified\":true}");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);
        assertThat(body(saved).get("isDefault").asBoolean()).isTrue();
        HttpResponse<String> invalid = phone.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"\",\"phone\":\"x\",\"region\":\"California\",\"city\":\"SF\",\"line1\":\"1 A St\",\"postalCode\":\"9410\"}}");
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(body(invalid).get("details").get("fields").has("postalCode")).isTrue();
        assertThat(body(phone.get("/api/buyer/v1/addresses"))).hasSize(1);

        // 新设备登录：发提醒邮件；邮件里的“不是我”链接登出该设备
        Browser laptop = new Browser();
        loginBuyer(laptop, email);
        String alert = mail.last("ann.flow@example.test").textBody();
        assertThat(mail.last("ann.flow@example.test").subject()).contains("New sign-in");
        String token = match(alert, "/account/sessions/revoke\\?token=(\\S+)");
        assertThat(body(phone.get("/api/buyer/v1/auth/sessions"))).hasSize(2);
        // 邮件链接打开的是买家站确认页；页面 POST 令牌才登出（邮件网关的 GET 预取不会误登出）
        Browser mailClient = new Browser();
        HttpResponse<String> revoked =
                mailClient.post("/api/buyer/v1/auth/sessions/revoke", "{\"token\":\"" + token + "\"}");
        assertThat(revoked.statusCode()).as(revoked.body()).isEqualTo(200);
        assertThat(body(revoked).get("revoked").asBoolean()).isTrue();
        assertThat(body(mailClient.post("/api/buyer/v1/auth/sessions/revoke", "{\"token\":\"" + token + "\"}"))
                        .get("revoked")
                        .asBoolean())
                .isFalse();
        assertThat(laptop.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
        assertThat(phone.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(200);

        // 登出
        assertThat(phone.post("/api/buyer/v1/auth/logout", null).statusCode()).isEqualTo(204);
        assertThat(phone.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
        assertThat(phone.get("/api/buyer/v1/addresses").statusCode()).isEqualTo(401);
    }

    @Test
    void staffLoginRequiresTotpAndPermissionsAreEnforced() throws Exception {
        Browser admin = new Browser();
        JsonNode first = body(admin.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        assertThat(first.get("status").asString()).isEqualTo("MFA_ENROLL_REQUIRED");
        assertThat(first.get("otpauthUri").asString()).startsWith("otpauth://totp/");
        HttpResponse<String> enrolled = admin.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + totp(first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        assertThat(body(enrolled).get("session").get("permissions").toString()).contains("*");
        assertThat(admin.cookies.getCookieStore().getCookies())
                .anyMatch(c -> c.getName().equals("SHOP_ADMIN_SID"));
        assertThat(admin.get("/api/admin/v1/session").statusCode()).isEqualTo(200);

        // 错误密码与错误验证码统一提示
        Browser stranger = new Browser();
        HttpResponse<String> bad = stranger.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"wrong-password-123\",\"totp\":\"000000\"}");
        assertThat(bad.statusCode()).isEqualTo(401);
        assertThat(body(bad).get("code").asString()).isEqualTo("AUTH_LOGIN_FAILED");

        // 创建“自营运营”员工：没有系统设置权限
        HttpResponse<String> created = admin.post(
                "/api/admin/v1/system/accounts",
                "{\"loginEmail\":\"ops@example.test\",\"name\":\"Ops\",\"roleIds\":[\"2\"]}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String opsId = body(created).get("accountId").asString();
        String initial = body(created).get("initialPassword").asString();
        Browser ops = new Browser();
        JsonNode opsFirst = body(ops.post(
                "/api/admin/v1/auth/login", "{\"email\":\"ops@example.test\",\"password\":\"" + initial + "\"}"));
        JsonNode opsLogin = body(ops.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + opsFirst.get("enrollToken").asString() + "\",\"totp\":\""
                        + totp(opsFirst.get("totpSecret").asString(), 0) + "\"}"));
        assertThat(opsLogin.get("session").get("mustChangePassword").asBoolean())
                .isTrue();
        assertThat(opsLogin.get("session").get("permissions").toString())
                .contains("product:offer")
                .doesNotContain("system:account");
        assertThat(ops.get("/api/admin/v1/system/accounts").statusCode()).isEqualTo(403);
        assertThat(ops.get("/api/admin/v1/session").statusCode()).isEqualTo(200);

        // 审计
        assertThat(body(admin.get("/api/admin/v1/system/audit-logs?action=system:account:create"))
                        .get("total")
                        .asLong())
                .isGreaterThanOrEqualTo(1);

        // 停用即下线；管理员不能停用自己
        assertThat(admin.post("/api/admin/v1/system/accounts/" + opsId + "/disable", null)
                        .statusCode())
                .isEqualTo(204);
        assertThat(ops.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
        String selfId = body(admin.get("/api/admin/v1/session")).get("staffId").asString();
        assertThat(admin.post("/api/admin/v1/system/accounts/" + selfId + "/disable", null)
                        .statusCode())
                .isEqualTo(403);

        // 员工会话 Cookie 与买家互不通用
        assertThat(admin.get("/api/buyer/v1/auth/session").statusCode()).isEqualTo(401);
    }

    /** 与服务端一致的 TOTP；offset 以步长计（同一步长的码只能用一次，测试按需取下一个）。 */
    static String totp(String secret, int offset) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.yuanyuan.user.domain.Totp").getMethod("code", String.class, long.class);
        long step = java.time.Instant.now().getEpochSecond() / 30 + offset;
        return (String) m.invoke(null, secret, step);
    }

    static String match(String text, String regex) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as(text).isTrue();
        return m.group(1);
    }
}
