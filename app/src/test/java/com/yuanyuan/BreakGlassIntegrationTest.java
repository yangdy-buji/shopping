package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.testing.MutableClock;
import com.yuanyuan.user.api.StaffAuthProperties;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 应急账号（变更 5-#785，计划 Task 8，规格 §7.8）：PASSPORT 模式下，开关 {@code shop.auth.break-glass.enabled} 开启时本地登录只接受
 * {@code break_glass=1} 的账号，仍要密码 + TOTP；会话绝对 2 小时并标记 breakGlass；每次登录写审计并给通知邮箱发信；权限取本地角色。
 *
 * <p>开关默认关闭（本类不设该属性）；需要开启的用例经 {@link StaffAuthProperties.BreakGlass#setEnabled} 打开，用例结束复位，
 * 免得为两种开关各起一套容器。真实 HTTP + Cookie，MySQL + Redis 容器；Passport 只需一个桩（启动时的权限目录同步）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "spring.datasource.hikari.connection-timeout=30000",
            "shop.messaging.routes.email=capture",
            "shop.auth.staff-mode=PASSPORT",
            "shop.auth.break-glass.notify=sec-a@example.test,sec-b@example.test",
            "shop.passport.client-id=shopping-admin",
            "shop.passport.client-secret=s3cret",
            "shop.passport.redirect-uri=https://admin.example.test/api/admin/v1/auth/passport/callback",
            "shop.passport.post-logout-redirect-uri=https://admin.example.test/login",
            "shop.passport.console-url=https://passport.example.test"
        })
@ActiveProfiles({"web", "test"})
class BreakGlassIntegrationTest {

    static final String PASSWORD = "Test-Admin-Password-1";
    static final List<String> NOTIFY = List.of("sec-a@example.test", "sec-b@example.test");
    static final HttpServer IDP;
    static final Random RANDOM = new SecureRandom();
    static final JsonMapper JSON = JsonMapper.builder().build();

    static {
        try {
            IDP = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            IDP.createContext("/", BreakGlassIntegrationTest::handle);
            IDP.start();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static String issuer() {
        return "http://127.0.0.1:" + IDP.getAddress().getPort();
    }

    /** Passport 桩：发现文档、服务令牌、服务接口一律成功（本类不走 OIDC 登录）。 */
    static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String base = issuer();
        String body;
        if (path.equals("/.well-known/openid-configuration")) {
            body = "{\"issuer\":\"" + base + "\",\"authorization_endpoint\":\"" + base + "/oauth2/authorize\","
                    + "\"token_endpoint\":\"" + base + "/oauth2/token\",\"jwks_uri\":\"" + base + "/oauth2/jwks\"}";
        } else if (path.equals("/oauth2/token")) {
            body = "{\"access_token\":\"svc\",\"token_type\":\"Bearer\",\"expires_in\":300}";
        } else if (path.equals("/oauth2/jwks")) {
            body = "{\"keys\":[]}";
        } else {
            body = "{}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    @AfterAll
    static void stopIdp() {
        IDP.stop(0);
    }

    @DynamicPropertySource
    static void passport(DynamicPropertyRegistry r) {
        r.add("shop.passport.issuer", BreakGlassIntegrationTest::issuer);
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

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(Instant.now());
        }

        @Bean
        CapturingEmailSender capturingEmailSender() {
            return new CapturingEmailSender();
        }
    }

    /** 邮件渠道的捕获供应商（经 shop.messaging.routes.email=capture 选中，替代 SMTP）。 */
    static class CapturingEmailSender implements ChannelProvider {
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

        List<OutboundMessage> to(String address) {
            return sent.stream().filter(m -> m.to().equals(address)).toList();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    StaffAuthProperties staffAuth;

    @Autowired
    CapturingEmailSender mail;

    @BeforeEach
    void reset() {
        clock.set(Instant.now());
    }

    @AfterEach
    void disable() {
        staffAuth.breakGlass().setEnabled(false);
    }

    void enable() {
        staffAuth.breakGlass().setEnabled(true);
    }

    // ---------- 用例 ----------

    @Test
    void disabledByDefaultEvenForBreakGlassAccount() throws Exception {
        assertThat(staffAuth.breakGlass().isEnabled()).isFalse();
        Staff bg = staff(true, 1L);
        Browser b = new Browser();
        assertThat(b.post("/api/admin/v1/auth/login", loginBody(bg.email(), PASSWORD, null))
                        .statusCode())
                .isEqualTo(404);
        assertThat(b.post("/api/admin/v1/auth/mfa/enroll", "{\"enrollToken\":\"t\",\"totp\":\"000000\"}")
                        .statusCode())
                .isEqualTo(404);
        // 关闭时与普通账号、不存在的账号一样：看不出谁是应急账号
        assertThat(b.post("/api/admin/v1/auth/login", loginBody(email("nobody"), PASSWORD, null))
                        .statusCode())
                .isEqualTo(404);
        assertThat(new Browser().get("/api/admin/v1/auth/config").body()).contains("\"breakGlass\":false");
    }

    @Test
    void enabledAllowsOnlyBreakGlassAccounts() throws Exception {
        enable();
        assertThat(new Browser().get("/api/admin/v1/auth/config").body()).contains("\"breakGlass\":true");

        // 普通账号：密码与 TOTP 都对也按登录失败处理，与密码错、账号不存在的响应相同（不暴露谁是应急账号）
        Staff normal = staff(false, 1L);
        Browser n = new Browser();
        String secret = enrollThenDemote(normal);
        HttpResponse<String> rejected =
                n.post("/api/admin/v1/auth/login", loginBody(normal.email(), PASSWORD, totp(secret, 0)));
        HttpResponse<String> wrongPassword =
                n.post("/api/admin/v1/auth/login", loginBody(normal.email(), "wrong-password-123", "000000"));
        HttpResponse<String> unknown =
                n.post("/api/admin/v1/auth/login", loginBody(email("nobody"), PASSWORD, "000000"));
        assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(401);
        assertThat(code(rejected)).isEqualTo("AUTH_LOGIN_FAILED");
        assertThat(wrongPassword.statusCode()).isEqualTo(401);
        assertThat(unknown.statusCode()).isEqualTo(401);
        assertThat(code(wrongPassword)).isEqualTo(code(rejected));
        assertThat(code(unknown)).isEqualTo(code(rejected));
        assertThat(n.get("/api/admin/v1/session").statusCode()).isEqualTo(401);

        // 普通账号未绑定 TOTP：也不给绑定令牌
        Staff unenrolled = staff(false, 1L);
        HttpResponse<String> noEnroll =
                new Browser().post("/api/admin/v1/auth/login", loginBody(unenrolled.email(), PASSWORD, null));
        assertThat(noEnroll.statusCode()).as(noEnroll.body()).isEqualTo(401);
        assertThat(code(noEnroll)).isEqualTo("AUTH_LOGIN_FAILED");

        // 应急账号：首次登录先绑定 TOTP，然后进入
        Staff bg = staff(true, 1L);
        Browser b = new Browser();
        JsonNode session = loginBreakGlass(b, bg);
        assertThat(session.get("staffId").asString()).isEqualTo(String.valueOf(bg.id()));
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(200);
    }

    @Test
    void stillRequiresTotp() throws Exception {
        enable();
        Staff bg = staff(true, 1L);
        Browser b = new Browser();
        String secret = enroll(b, bg);
        b.post("/api/admin/v1/auth/logout", null);

        Browser c = new Browser();
        HttpResponse<String> noTotp = c.post("/api/admin/v1/auth/login", loginBody(bg.email(), PASSWORD, null));
        assertThat(noTotp.statusCode()).as(noTotp.body()).isEqualTo(401);
        assertThat(code(noTotp)).isEqualTo("AUTH_LOGIN_FAILED");
        HttpResponse<String> badTotp = c.post("/api/admin/v1/auth/login", loginBody(bg.email(), PASSWORD, "000000"));
        assertThat(badTotp.statusCode()).isEqualTo(401);
        assertThat(c.get("/api/admin/v1/session").statusCode()).isEqualTo(401);

        HttpResponse<String> ok = c.post("/api/admin/v1/auth/login", loginBody(bg.email(), PASSWORD, totp(secret, 1)));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(JSON.readTree(ok.body()).get("status").asString()).isEqualTo("LOGGED_IN");
    }

    @Test
    void sessionLastsTwoHours() throws Exception {
        enable();
        Staff bg = staff(true, 1L);
        Browser b = new Browser();
        Instant loginAt = clock.instant();
        loginBreakGlass(b, bg);

        LocalDateTime expires = jdbc.sql("SELECT expires_at FROM auth_session WHERE account_type = 'ADMIN'"
                        + " AND account_id = :id ORDER BY id DESC LIMIT 1")
                .param("id", bg.id())
                .query(LocalDateTime.class)
                .single();
        assertThat(Duration.between(loginAt, expires.toInstant(ZoneOffset.UTC)).abs())
                .isBetween(Duration.ofMinutes(119), Duration.ofMinutes(121));

        clock.advance(Duration.ofMinutes(118));
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(3));
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
    }

    @Test
    void sessionFlagged() throws Exception {
        enable();
        Staff bg = staff(true, 1L);
        Browser b = new Browser();
        JsonNode login = loginBreakGlass(b, bg);
        assertThat(login.get("breakGlass").asBoolean()).isTrue();
        assertThat(login.get("authMode").asString()).isEqualTo("LOCAL");
        JsonNode session = JSON.readTree(b.get("/api/admin/v1/session").body());
        assertThat(session.get("breakGlass").asBoolean()).isTrue();
        assertThat(session.get("authMode").asString()).isEqualTo("LOCAL");
    }

    @Test
    void breakGlassSessionCanChangeOwnPassword() throws Exception {
        enable();
        Staff bg = staff(true, 1L);
        Browser b = new Browser();
        loginBreakGlass(b, bg);
        HttpResponse<String> changed = b.post(
                "/api/admin/v1/auth/password",
                "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Another-Password-12\"}");
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(204);
    }

    @Test
    void loginAuditedAndNotified() throws Exception {
        enable();
        Staff bg = staff(true, 1L);
        int before = mail.sent.size();
        // 首次登录绑定 TOTP 即登录：算一次应急登录
        Browser first = new Browser();
        String secret = enroll(first, bg);
        assertBreakGlassLogin(bg, first.ip, 1);
        // 再用密码 + TOTP 登录：又一次
        Browser second = new Browser();
        HttpResponse<String> r =
                second.post("/api/admin/v1/auth/login", loginBody(bg.email(), PASSWORD, totp(secret, 1)));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertBreakGlassLogin(bg, second.ip, 2);
        assertThat(mail.sent.size() - before).isEqualTo(2 * NOTIFY.size());
    }

    /** 第 n 次应急登录：审计 n 条，最新一条的 IP 为本次；每个通知邮箱收到一封带本次 IP 的信（时间 UTC 与洛杉矶、账号掩码，不含完整邮箱）。 */
    void assertBreakGlassLogin(Staff bg, String ip, int n) {
        List<java.util.Map<String, Object>> audits = jdbc.sql("SELECT * FROM operation_log"
                        + " WHERE action = 'system:break-glass:login' AND account_type = 'ADMIN' AND account_id = :id"
                        + " ORDER BY id")
                .param("id", bg.id())
                .query()
                .listOfRows();
        assertThat(audits).hasSize(n);
        assertThat(audits.getLast().get("target_type")).isEqualTo("ADMIN_ACCOUNT");
        assertThat(audits.getLast().get("target_id")).isEqualTo(String.valueOf(bg.id()));
        assertThat(audits.getLast().get("ip")).isEqualTo(ip);
        for (String to : NOTIFY) {
            List<OutboundMessage> got =
                    mail.to(to).stream().filter(m -> m.textBody().contains(ip)).toList();
            assertThat(got).as(to).hasSize(1);
            OutboundMessage m = got.getFirst();
            assertThat(m.subject()).containsIgnoringCase("break-glass");
            assertThat(m.textBody())
                    .contains("UTC")
                    .contains("Los Angeles")
                    .doesNotContain(bg.email())
                    .contains(bg.email().substring(bg.email().indexOf('@')));
        }
    }

    @Test
    void breakGlassPermissionsFromLocalRoles() throws Exception {
        enable();
        // 预设角色 2：自营运营（有 product:offer，没有 system:account）
        Staff ops = staff(true, 2L);
        Browser b = new Browser();
        JsonNode session = loginBreakGlass(b, ops);
        assertThat(session.get("permissions").toString())
                .contains("\"product:offer\"")
                .doesNotContain("system:account");
        assertThat(b.get("/api/admin/v1/system/audit-logs").statusCode()).isEqualTo(403);

        // 没有本地角色：能登录，但没有任何权限点
        Staff bare = staff(true);
        Browser c = new Browser();
        JsonNode none = loginBreakGlass(c, bare);
        assertThat(none.get("permissions").size()).isZero();
    }

    @Test
    void breakGlassAccountsListedAndResetInPassportMode() throws Exception {
        // I5：PASSPORT 模式下后台“员工账号”页的“应急账号”一节：只列 break_glass = 1 的账号，可重置凭证（其他账号 409）
        enable();
        Staff admin = staff(true, 1L);
        Staff keeper = staff(true, 2L);
        Staff normal = staff(false, 1L);
        Browser b = new Browser();
        loginBreakGlass(b, admin);

        HttpResponse<String> list = b.get("/api/admin/v1/system/accounts/break-glass");
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        List<String> ids = new java.util.ArrayList<>();
        JSON.readTree(list.body()).forEach(a -> ids.add(a.get("accountId").asString()));
        assertThat(ids).contains(String.valueOf(admin.id()), String.valueOf(keeper.id()));
        assertThat(ids).doesNotContain(String.valueOf(normal.id()));
        assertThat(ids).doesNotContain("1");

        // M10：重置应急账号的凭证也通知 notify 邮箱（重置后由重置人掌握初始密码，绕开了 Passport）
        int before = mail.sent.size();
        HttpResponse<String> reset = b.post("/api/admin/v1/system/accounts/" + keeper.id() + "/reset", null);
        assertThat(reset.statusCode()).as(reset.body()).isEqualTo(200);
        assertThat(JSON.readTree(reset.body()).get("initialPassword").asString())
                .isNotBlank();
        for (String to : NOTIFY) {
            List<OutboundMessage> got = mail.to(to).stream()
                    .filter(m -> m.subject().toLowerCase(java.util.Locale.ROOT).contains("reset"))
                    .filter(m -> m.textBody().contains(String.valueOf(keeper.id())))
                    .toList();
            assertThat(got).as(to).hasSize(1);
            assertThat(got.getFirst().textBody())
                    .contains(b.ip)
                    .doesNotContain(keeper.email())
                    .contains(String.valueOf(admin.id()));
        }
        assertThat(mail.sent.size() - before).isEqualTo(NOTIFY.size());

        // 再重置一次：每次都通知（幂等键按次区分）
        assertThat(b.post("/api/admin/v1/system/accounts/" + keeper.id() + "/reset", null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(mail.sent.size() - before).isEqualTo(2 * NOTIFY.size());

        assertThat(b.post("/api/admin/v1/system/accounts/" + normal.id() + "/reset", null)
                        .statusCode())
                .isEqualTo(409);

        // 没有 system:account 的会话看不到列表
        Staff ops = staff(true, 2L);
        Browser o = new Browser();
        loginBreakGlass(o, ops);
        assertThat(o.get("/api/admin/v1/system/accounts/break-glass").statusCode())
                .isEqualTo(403);
    }

    // ---------- 帮助方法 ----------

    record Staff(long id, String email) {}

    static String email(String tag) {
        return tag + "-" + UUID.randomUUID().toString().substring(0, 8) + "@staff.test";
    }

    /** 建本地账号（运维 SQL 的等价物）：密码沿用种子管理员的哈希（{@link #PASSWORD}），未绑定 TOTP，不要求改密。 */
    Staff staff(boolean breakGlass, long... roleIds) {
        long id = 9_000_000_000L + RANDOM.nextInt(1_000_000_000);
        String email = email(breakGlass ? "bg" : "staff");
        jdbc.sql("INSERT INTO admin_account (id, login_email, password_hash, name, status, must_change_password,"
                        + " break_glass, created_at, updated_at)"
                        + " SELECT :id, :email, password_hash, :name, 'ACTIVE', 0, :bg, UTC_TIMESTAMP(3),"
                        + " UTC_TIMESTAMP(3) FROM admin_account WHERE login_email = 'admin@example.test'")
                .param("id", id)
                .param("email", email)
                .param("name", "Staff " + id)
                .param("bg", breakGlass ? 1 : 0)
                .update();
        for (long roleId : roleIds) {
            jdbc.sql("INSERT INTO admin_account_role (account_id, role_id) VALUES (:a, :r)")
                    .param("a", id)
                    .param("r", roleId)
                    .update();
        }
        return new Staff(id, email);
    }

    /** 给普通账号绑定 TOTP：模式是启动配置、无法临时切回 LOCAL，先把它标成应急账号绑定，再改回普通账号。 */
    String enrollThenDemote(Staff s) throws Exception {
        jdbc.sql("UPDATE admin_account SET break_glass = 1 WHERE id = :id")
                .param("id", s.id())
                .update();
        Browser b = new Browser();
        String secret = enroll(b, s);
        b.post("/api/admin/v1/auth/logout", null);
        jdbc.sql("UPDATE admin_account SET break_glass = 0 WHERE id = :id")
                .param("id", s.id())
                .update();
        // 同一步长的码只能用一次：后续登录用下一个步长
        clock.advance(Duration.ofSeconds(30));
        return secret;
    }

    /** 首次登录：密码 → MFA_ENROLL_REQUIRED → 绑定并登录；返回 TOTP 密钥。 */
    String enroll(Browser b, Staff s) throws Exception {
        HttpResponse<String> first = b.post("/api/admin/v1/auth/login", loginBody(s.email(), PASSWORD, null));
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        JsonNode f = JSON.readTree(first.body());
        assertThat(f.get("status").asString()).isEqualTo("MFA_ENROLL_REQUIRED");
        String secret = f.get("totpSecret").asString();
        HttpResponse<String> enrolled = b.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + f.get("enrollToken").asString() + "\",\"totp\":\"" + totp(secret, 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        return secret;
    }

    /** 应急账号完整登录：绑定 TOTP 后登出，再用密码 + TOTP 登录；返回登录响应里的会话。 */
    JsonNode loginBreakGlass(Browser b, Staff s) throws Exception {
        String secret = enroll(new Browser(), s);
        HttpResponse<String> r = b.post("/api/admin/v1/auth/login", loginBody(s.email(), PASSWORD, totp(secret, 1)));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        JsonNode body = JSON.readTree(r.body());
        assertThat(body.get("status").asString()).isEqualTo("LOGGED_IN");
        return body.get("session");
    }

    static String loginBody(String email, String password, String totp) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\""
                + (totp == null ? "" : ",\"totp\":\"" + totp + "\"") + "}";
    }

    static String code(HttpResponse<String> r) {
        return JSON.readTree(r.body()).get("code").asString();
    }

    /** 与服务端一致的 TOTP（按测试时钟）；offset 以步长计（同一步长的码只能用一次）。 */
    String totp(String secret, int offset) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.yuanyuan.user.domain.Totp").getMethod("code", String.class, long.class);
        long step = clock.instant().getEpochSecond() / 30 + offset;
        return (String) m.invoke(null, secret, step);
    }

    /** 一个浏览器：独立 Cookie，自动带 XSRF；每个浏览器一个来源 IP（经可信回环代理的 X-Forwarded-For）。 */
    class Browser {
        final String ip = "10." + RANDOM.nextInt(256) + "." + RANDOM.nextInt(256) + "." + (1 + RANDOM.nextInt(254));
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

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
                get("/api/admin/v1/auth/config");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .header("X-Forwarded-For", ip)
                            .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body))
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
}
