package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.common.testing.MutableClock;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.StaffDirectoryApi;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Passport 安全事件（SET）接收（变更 5-#785，计划 Task 5，规格 §7.4）：模拟 Passport（发现文档、JWKS、令牌端点、userinfo、服务接口），
 * 本地签发 RS256 ID Token 完成真实登录，再签发 {@code typ: secevent+jwt} 的事件 POST 到 {@code /auth/passport/events}；MySQL + Redis
 * 容器。事件格式与 Passport 实现一致（{@code aud} 为单个字符串、{@code externalId} 可为 null）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "spring.datasource.hikari.connection-timeout=30000",
            "shop.auth.staff-mode=PASSPORT",
            "shop.passport.client-id=shopping-admin",
            "shop.passport.client-secret=s3cret",
            "shop.passport.redirect-uri=https://admin.example.test/api/admin/v1/auth/passport/callback",
            "shop.passport.post-logout-redirect-uri=https://admin.example.test/login",
            "shop.passport.console-url=https://passport.example.test"
        })
@ActiveProfiles({"web", "test"})
class PassportEventIntegrationTest {

    static final String CLIENT_ID = "shopping-admin";
    static final String EVENTS = "/api/admin/v1/auth/passport/events";
    static final HttpServer IDP;
    static final RSAKey SIGNING;
    static final AtomicReference<Map<String, Object>[]> NEXT = new AtomicReference<>();
    static final Map<String, Map<String, Object>> USERINFO = new ConcurrentHashMap<>();
    /** Passport 当前的成员（sub → MemberItem）；不在其中的 sub 查成员返回 404 member_not_found。 */
    static final Map<String, Map<String, Object>> MEMBERS = new ConcurrentHashMap<>();
    /** 成员查询次数。 */
    static final AtomicInteger MEMBER_LOOKUPS = new AtomicInteger();
    /** 置位时成员查询返回 503（Passport 不可用）。 */
    static volatile boolean membersDown;
    /** 置位时，下一次登录在读库确认 ACTIVE 之后、建会话之前插入投递这个事件（登录与事件并发）。 */
    static final AtomicReference<String> DURING_LOGIN = new AtomicReference<>();

    static final AtomicInteger TOKENS = new AtomicInteger();
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final java.util.Random RANDOM = new java.security.SecureRandom();

    /** 置位时，影子账号同步的审计写入会登记一个在提交前抛异常的事务同步：模拟提交失败。 */
    static volatile boolean failCommit;

    static {
        try {
            SIGNING = new RSAKeyGenerator(2048).keyID("pp-1").generate();
            IDP = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            IDP.createContext("/", PassportEventIntegrationTest::handle);
            IDP.start();
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static String issuer() {
        return "http://127.0.0.1:" + IDP.getAddress().getPort();
    }

    static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String base = issuer();
        switch (path) {
            case "/.well-known/openid-configuration" ->
                respond(
                        ex,
                        200,
                        "{\"issuer\":\"" + base + "\",\"authorization_endpoint\":\"" + base + "/oauth2/authorize\","
                                + "\"token_endpoint\":\"" + base + "/oauth2/token\",\"userinfo_endpoint\":\"" + base
                                + "/userinfo\",\"jwks_uri\":\"" + base + "/oauth2/jwks\",\"end_session_endpoint\":\""
                                + base + "/connect/logout\"}");
            case "/oauth2/jwks" -> respond(ex, 200, new JWKSet(SIGNING.toPublicJWK()).toString());
            case "/oauth2/token" -> token(ex, body);
            case "/userinfo" -> {
                String auth = ex.getRequestHeaders().getFirst("Authorization");
                Map<String, Object> info = auth == null ? null : USERINFO.get(auth.substring("Bearer ".length()));
                if (info == null) {
                    respond(ex, 401, "{\"error\":\"invalid_token\"}");
                } else {
                    respond(ex, 200, JSON.writeValueAsString(info));
                }
            }
            default -> {
                String memberPrefix = "/api/service/apps/shopping/members/";
                if ("GET".equals(ex.getRequestMethod())
                        && path.startsWith(memberPrefix)
                        && path.indexOf('/', memberPrefix.length()) < 0) {
                    MEMBER_LOOKUPS.incrementAndGet();
                    Map<String, Object> m = MEMBERS.get(path.substring(memberPrefix.length()));
                    if (membersDown) {
                        respond(ex, 503, "{\"error\":\"temporarily_unavailable\"}");
                    } else if (m == null) {
                        respond(ex, 404, "{\"error\":\"member_not_found\"}");
                    } else {
                        respond(ex, 200, JSON.writeValueAsString(m));
                    }
                } else if (path.startsWith("/api/service/")) {
                    respond(ex, 200, "{}");
                } else {
                    respond(ex, 404, "{\"error\":\"not_found\"}");
                }
            }
        }
    }

    static void token(HttpExchange ex, String body) throws IOException {
        if (body.contains("grant_type=client_credentials")) {
            respond(
                    ex,
                    200,
                    "{\"access_token\":\"svc-" + TOKENS.incrementAndGet()
                            + "\",\"token_type\":\"Bearer\",\"expires_in\":300}");
            return;
        }
        Map<String, Object>[] plan = NEXT.getAndSet(null);
        if (plan == null) {
            respond(ex, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        try {
            Instant now = Instant.now();
            JWTClaimsSet.Builder b = new JWTClaimsSet.Builder()
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(600)));
            plan[0].forEach(b::claim);
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("pp-1").build(), b.build());
            jwt.sign(new RSASSASigner(SIGNING));
            String accessToken = "at-" + TOKENS.incrementAndGet();
            USERINFO.put(accessToken, plan[1]);
            respond(
                    ex,
                    200,
                    "{\"access_token\":\"" + accessToken + "\",\"id_token\":\"" + jwt.serialize()
                            + "\",\"token_type\":\"Bearer\",\"expires_in\":300}");
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    @AfterAll
    static void stopIdp() {
        IDP.stop(0);
    }

    @DynamicPropertySource
    static void passport(DynamicPropertyRegistry r) {
        r.add("shop.passport.issuer", PassportEventIntegrationTest::issuer);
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
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    @MockitoSpyBean
    AuditApi audit;

    @MockitoSpyBean
    StaffDirectoryApi directory;

    @BeforeEach
    void reset() {
        clock.set(Instant.now());
        NEXT.set(null);
        failCommit = false;
        membersDown = false;
        DURING_LOGIN.set(null);
        doAnswer(inv -> {
                    Object staff = inv.callRealMethod();
                    String event = DURING_LOGIN.getAndSet(null);
                    if (event != null) {
                        assertThat(post(event)).isEqualTo(202);
                    }
                    return staff;
                })
                .when(directory)
                .resolveForLogin(any(), any(), any());
        doAnswer(inv -> {
                    AuditApi.AuditRecordCommand cmd = inv.getArgument(0);
                    if (failCommit && "system:account:sync".equals(cmd.action())) {
                        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                            @Override
                            public void beforeCommit(boolean readOnly) {
                                throw new IllegalStateException("simulated commit failure");
                            }
                        });
                    }
                    return inv.callRealMethod();
                })
                .when(audit)
                .record(any());
    }

    @AfterEach
    void clearFlag() {
        failCommit = false;
    }

    /** 每个浏览器一个来源 IP（发起登录按 IP 限频）。 */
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

        int session() throws Exception {
            return get("/api/admin/v1/session").statusCode();
        }
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    // ---------- 帮助方法 ----------

    static String sub() {
        return "sub-" + UUID.randomUUID();
    }

    /** 与 PassportLoginController.REVOCATION_SKEW 一致（包级可见，测试在另一个包）。 */
    static final Duration REVOCATION_SKEW = Duration.ofSeconds(2);

    static String email(String tag) {
        return tag + "-" + UUID.randomUUID().toString().substring(0, 8) + "@staff.test";
    }

    /** 完整走一遍登录，返回回调的 Location。 */
    @SuppressWarnings("unchecked")
    String login(Browser b, String sub, String email) throws Exception {
        // 测试时钟不走：每次登录前拨快，使之前写下的删会话标记早于本次登录开始减去时钟偏差容忍（2 秒）
        clock.set(clock.instant().plus(REVOCATION_SKEW).plusMillis(1));
        HttpResponse<String> r = b.get("/api/admin/v1/auth/passport/start");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(302);
        Map<String, String> q = new HashMap<>();
        for (String kv : URI.create(r.headers().firstValue("Location").orElseThrow())
                .getRawQuery()
                .split("&")) {
            String[] p = kv.split("=", 2);
            q.put(p[0], URLDecoder.decode(p[1], StandardCharsets.UTF_8));
        }
        Map<String, Object> authz = new LinkedHashMap<>();
        authz.put("app", "shopping");
        authz.put("scope", "platform");
        authz.put("roles", List.of("ops"));
        authz.put("permissions", List.of("*"));
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("iss", issuer());
        c.put("aud", CLIENT_ID);
        c.put("sub", sub);
        c.put("nonce", q.get("nonce"));
        c.put("auth_time", Instant.now().minusSeconds(60).getEpochSecond());
        c.put("amr", List.of("pwd", "otp"));
        c.put("acr", "urn:passport:acr:mfa");
        c.put("authz", authz);
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("sub", sub);
        info.put("email", email);
        info.put("name", "Staff " + sub.substring(4, 10));
        NEXT.set(new Map[] {c, info});
        Map<String, Object> m = MEMBERS.computeIfAbsent(sub, k -> new ConcurrentHashMap<>());
        m.put("sub", sub);
        m.put("username", sub.substring(4, 12));
        m.put("email", email);
        m.put("name", info.get("name"));
        m.putIfAbsent("accountEnabled", true);
        m.putIfAbsent("status", "ACTIVE");
        m.put("roles", List.of("ops"));
        m.put("updatedAt", Instant.now().toString());
        HttpResponse<String> cb = b.get("/api/admin/v1/auth/passport/callback?code=c-" + UUID.randomUUID() + "&state="
                + URLEncoder.encode(q.get("state"), StandardCharsets.UTF_8));
        assertThat(cb.statusCode()).as(cb.body()).isEqualTo(302);
        return cb.headers().firstValue("Location").orElseThrow();
    }

    Browser loggedIn(String sub, String email) throws Exception {
        Browser b = new Browser();
        assertThat(login(b, sub, email)).isEqualTo("/");
        assertThat(b.session()).isEqualTo(200);
        return b;
    }

    /** Passport 上该成员变为 status / accountEnabled（查成员时返回），并给出 Passport 为此发出的 SET 声明。 */
    static JWTClaimsSet.Builder changed(String sub, String type, String status, boolean accountEnabled) {
        Map<String, Object> m = MEMBERS.get(sub);
        if (m != null) {
            m.put("status", status);
            m.put("accountEnabled", accountEnabled);
            m.put("updatedAt", Instant.now().toString());
        }
        return set(sub, type, status, accountEnabled);
    }

    /** Passport 格式的 SET 声明（不改 Passport 上的成员）。 */
    static JWTClaimsSet.Builder set(String sub, String type, String status, boolean accountEnabled) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("app", "shopping");
        event.put("scope", "platform");
        event.put("status", status);
        event.put("accountEnabled", accountEnabled);
        event.put("externalId", null);
        event.put("reason", "member.status");
        Map<String, Object> subId = new LinkedHashMap<>();
        subId.put("format", "iss_sub");
        subId.put("iss", issuer());
        subId.put("sub", sub);
        return new JWTClaimsSet.Builder()
                .issuer(issuer())
                .audience(CLIENT_ID)
                .issueTime(new Date())
                .jwtID(UUID.randomUUID().toString())
                .claim("sub_id", subId)
                .claim("events", Map.of(issuer() + "/events/" + type, event));
    }

    static String sign(JWTClaimsSet claims, RSAKey key, JOSEObjectType typ) throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256)
                        .type(typ)
                        .keyID(key.getKeyID())
                        .build(),
                claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    static String sign(JWTClaimsSet claims) throws Exception {
        return sign(claims, SIGNING, new JOSEObjectType("secevent+jwt"));
    }

    /** 不带 Cookie、不带 CSRF 令牌，与 Passport 的投递一致。 */
    int post(String jwt) throws Exception {
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri(EVENTS))
                                .header("Content-Type", "application/secevent+jwt")
                                .POST(HttpRequest.BodyPublishers.ofString(jwt))
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .statusCode();
    }

    String status(String sub) {
        return jdbc.sql("SELECT status FROM admin_account WHERE idp_subject = :s")
                .param("s", sub)
                .query(String.class)
                .single();
    }

    // ---------- 用例 ----------

    @Test
    void validEventRevokesAllSessionsOfThatStaff() throws Exception {
        String sub = sub();
        String mail = email("rev");
        Browser one = loggedIn(sub, mail);
        Browser two = loggedIn(sub, mail);
        Browser other = loggedIn(sub(), email("other"));

        // 角色变化：状态不变，也要删会话（下次登录重新取权限）
        assertThat(post(sign(changed(sub, "role-changed", "ACTIVE", true).build())))
                .isEqualTo(202);

        assertThat(one.session()).isEqualTo(401);
        assertThat(two.session()).isEqualTo(401);
        assertThat(other.session()).isEqualTo(200);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        // 设备登录记录同时吊销
        long id = jdbc.sql("SELECT id FROM admin_account WHERE idp_subject = :s")
                .param("s", sub)
                .query(Long.class)
                .single();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM auth_session WHERE account_type = 'ADMIN' AND account_id = :id"
                                + " AND revoked_at IS NULL")
                        .param("id", id)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void suspendedEventDisablesShadow() throws Exception {
        String sub = sub();
        String mail = email("susp");
        Browser b = loggedIn(sub, mail);
        // Passport 上同时改了邮箱与姓名：事件不带这两项，重新取成员后同步
        String newMail = email("susp-new");
        MEMBERS.get(sub).put("email", newMail);
        MEMBERS.get(sub).put("name", "Renamed Staff");

        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true).build())))
                .isEqualTo(202);

        assertThat(status(sub)).isEqualTo("DISABLED");
        assertThat(b.session()).isEqualTo(401);
        assertThat(jdbc.sql("SELECT login_email FROM admin_account WHERE idp_subject = :s")
                        .param("s", sub)
                        .query(String.class)
                        .single())
                .isEqualTo(newMail);
        assertThat(jdbc.sql("SELECT name FROM admin_account WHERE idp_subject = :s")
                        .param("s", sub)
                        .query(String.class)
                        .single())
                .isEqualTo("Renamed Staff");
        // 停用已提交：之后的登录回调以库为准拒绝（Review Focus 2）
        assertThat(login(new Browser(), sub, mail)).isEqualTo("/login?error=account_disabled");
        // 状态变化写同步审计
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'system:account:sync' AND target_id ="
                                + " (SELECT CAST(id AS CHAR) FROM admin_account WHERE idp_subject = :s)")
                        .param("s", sub)
                        .query(Long.class)
                        .single())
                .isEqualTo(1);

        // 账号在 Passport 被停用（成员仍为 ACTIVE）同样停用影子账号
        String sub2 = sub();
        loggedIn(sub2, email("off"));
        assertThat(post(sign(changed(sub2, "user-changed", "ACTIVE", false).build())))
                .isEqualTo(202);
        assertThat(status(sub2)).isEqualTo("DISABLED");

        // 恢复后可再登录
        assertThat(post(sign(changed(sub, "member-changed", "ACTIVE", true).build())))
                .isEqualTo(202);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(login(new Browser(), sub, mail)).isEqualTo("/");
    }

    @Test
    void badSignatureRejected() throws Exception {
        String sub = sub();
        Browser b = loggedIn(sub, email("sig"));
        // 同一 kid、不同密钥
        RSAKey forged = new RSAKeyGenerator(2048).keyID("pp-1").generate();
        assertThat(post(sign(
                        changed(sub, "member-changed", "SUSPENDED", true).build(),
                        forged,
                        new JOSEObjectType("secevent+jwt"))))
                .isEqualTo(400);
        assertThat(post("not-a-jwt")).isEqualTo(400);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(b.session()).isEqualTo(200);
    }

    @Test
    void idTokenTypeRejected() throws Exception {
        String sub = sub();
        Browser b = loggedIn(sub, email("typ"));
        JWTClaimsSet claims = changed(sub, "member-changed", "SUSPENDED", true).build();
        // typ: JWT（ID Token 的类型）与缺 typ 都不当作 SET
        assertThat(post(sign(claims, SIGNING, JOSEObjectType.JWT))).isEqualTo(400);
        assertThat(post(sign(claims, SIGNING, null))).isEqualTo(400);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(b.session()).isEqualTo(200);
    }

    @Test
    void wrongAudienceRejected() throws Exception {
        String sub = sub();
        Browser b = loggedIn(sub, email("aud"));
        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true)
                        .audience("another-client")
                        .build())))
                .isEqualTo(400);
        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true)
                        .issuer("https://evil.example.test")
                        .build())))
                .isEqualTo(400);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(b.session()).isEqualTo(200);
        // 数组形式的 aud 含本客户端：接受
        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true)
                        .audience(List.of(CLIENT_ID))
                        .build())))
                .isEqualTo(202);
        assertThat(status(sub)).isEqualTo("DISABLED");
    }

    @Test
    void staleIatRejected() throws Exception {
        String sub = sub();
        Browser b = loggedIn(sub, email("iat"));
        Instant now = clock.instant();
        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true)
                        .issueTime(Date.from(now.minusSeconds(301)))
                        .build())))
                .isEqualTo(400);
        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true)
                        .issueTime(Date.from(now.plusSeconds(301)))
                        .build())))
                .isEqualTo(400);
        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true)
                        .issueTime(null)
                        .build())))
                .isEqualTo(400);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(b.session()).isEqualTo(200);
        // 窗口内（4 分钟前）接受
        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true)
                        .issueTime(Date.from(now.minusSeconds(240)))
                        .build())))
                .isEqualTo(202);
        assertThat(status(sub)).isEqualTo("DISABLED");
    }

    @Test
    void replayedJtiIgnored() throws Exception {
        String sub = sub();
        String mail = email("jti");
        loggedIn(sub, mail);
        String jwt = sign(changed(sub, "member-changed", "SUSPENDED", true).build());
        assertThat(post(jwt)).isEqualTo(202);
        assertThat(status(sub)).isEqualTo("DISABLED");
        String jti = SignedJWT.parse(jwt).getJWTClaimsSet().getJWTID();

        // 之后被重新启用（如对账）并重新登录；重放同一事件不再处理
        jdbc.sql("UPDATE admin_account SET status = 'ACTIVE' WHERE idp_subject = :s")
                .param("s", sub)
                .update();
        Browser b = loggedIn(sub, mail);
        assertThat(post(jwt)).isEqualTo(202);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(b.session()).isEqualTo(200);

        // 重试的投递带新的 iat、同一 jti：同样不重复处理
        assertThat(post(sign(changed(sub, "member-changed", "SUSPENDED", true)
                        .jwtID(jti)
                        .build())))
                .isEqualTo(202);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(b.session()).isEqualTo(200);
    }

    @Test
    void unknownSubjectAccepted() throws Exception {
        String sub = sub();
        assertThat(post(sign(changed(sub, "member-changed", "ACTIVE", true).build())))
                .isEqualTo(202);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM admin_account WHERE idp_subject = :s")
                        .param("s", sub)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void unknownSubjectDoesNotQueryPassport() throws Exception {
        int before = MEMBER_LOOKUPS.get();
        assertThat(post(sign(set(sub(), "member-changed", "ACTIVE", true).build())))
                .isEqualTo(202);
        assertThat(MEMBER_LOOKUPS.get()).isEqualTo(before);
    }

    @Test
    void staleRetryDoesNotOverwriteNewerStatus() throws Exception {
        String sub = sub();
        String mail = email("stale");
        Browser b = loggedIn(sub, mail);
        // 先停用后恢复：停用事件的重试晚于恢复到达。载荷是 SUSPENDED，Passport 上已是 ACTIVE
        assertThat(post(sign(set(sub, "member-changed", "SUSPENDED", true).build())))
                .isEqualTo(202);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        // 仍删会话（下次登录重新取权限）
        assertThat(b.session()).isEqualTo(401);

        // 反过来：恢复事件的载荷是 ACTIVE，Passport 上已再次停用
        MEMBERS.get(sub).put("status", "SUSPENDED");
        assertThat(post(sign(set(sub, "member-changed", "ACTIVE", true).build())))
                .isEqualTo(202);
        assertThat(status(sub)).isEqualTo("DISABLED");
    }

    @Test
    void removedMemberDisablesShadow() throws Exception {
        String sub = sub();
        Browser b = loggedIn(sub, email("removed"));
        MEMBERS.remove(sub);
        assertThat(post(sign(set(sub, "member-changed", "ACTIVE", true).build())))
                .isEqualTo(202);
        assertThat(status(sub)).isEqualTo("DISABLED");
        assertThat(b.session()).isEqualTo(401);
    }

    @Test
    void passportUnreachableIsRetried() throws Exception {
        String sub = sub();
        Browser b = loggedIn(sub, email("down"));
        String jwt = sign(changed(sub, "member-changed", "SUSPENDED", true).build());
        membersDown = true;
        assertThat(post(jwt)).isEqualTo(500);
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(b.session()).isEqualTo(200);

        membersDown = false;
        assertThat(post(jwt)).isEqualTo(202);
        assertThat(status(sub)).isEqualTo("DISABLED");
        assertThat(b.session()).isEqualTo(401);
    }

    @Test
    void eventDuringLoginRevokesTheNewSession() throws Exception {
        String sub = sub();
        String mail = email("race");
        Browser earlier = loggedIn(sub, mail);
        // 角色变化（状态仍 ACTIVE）在回调读库确认 ACTIVE 之后、会话记录写下之前处理完：删会话删不到新会话，由标记作废
        DURING_LOGIN.set(sign(changed(sub, "role-changed", "ACTIVE", true).build()));
        Browser racing = new Browser();
        assertThat(login(racing, sub, mail)).isEqualTo("/login?error=session_revoked");
        assertThat(racing.session()).isEqualTo(401);
        assertThat(earlier.session()).isEqualTo(401);
        assertThat(DURING_LOGIN.get()).isNull();

        // 之后重新登录不受旧标记影响
        assertThat(login(new Browser(), sub, mail)).isEqualTo("/");
    }

    @Test
    void revokeHappensAfterCommit() throws Exception {
        String sub = sub();
        String mail = email("commit");
        Browser one = loggedIn(sub, mail);
        Browser two = loggedIn(sub, mail);
        String jwt = sign(changed(sub, "member-changed", "SUSPENDED", true).build());

        failCommit = true;
        assertThat(post(jwt)).isEqualTo(500);
        // 提交失败：状态未改，会话不删
        assertThat(status(sub)).isEqualTo("ACTIVE");
        assertThat(one.session()).isEqualTo(200);
        assertThat(two.session()).isEqualTo(200);

        // 失败的事件没有记入去重：Passport 用同一 jti 重试时照常处理
        failCommit = false;
        assertThat(post(jwt)).isEqualTo(202);
        assertThat(status(sub)).isEqualTo("DISABLED");
        assertThat(one.session()).isEqualTo(401);
        assertThat(two.session()).isEqualTo(401);
    }

    @Test
    void noCsrfNeeded() throws Exception {
        String sub = sub();
        Browser b = loggedIn(sub, email("csrf"));
        // 没有 XSRF-TOKEN Cookie 与请求头（post 用的是全新客户端）
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri(EVENTS))
                                .header("Content-Type", "application/secevent+jwt")
                                .POST(HttpRequest.BodyPublishers.ofString(
                                        sign(changed(sub, "member-changed", "SUSPENDED", true)
                                                .build())))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(202);
        assertThat(b.session()).isEqualTo(401);
    }
}
