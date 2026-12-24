package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 员工经 Passport（OIDC）登录（变更 5-#785，计划 Task 3，规格 §7.2）：模拟 Passport（发现文档、JWKS、令牌端点、userinfo、
 * 服务接口），本地签发 RS256 ID Token；真实 HTTP + Cookie，MySQL + Redis 容器。
 *
 * <p>与 Passport 的实际实现一致：ID Token 只带 sub、auth_time、amr、acr、authz（不带 email、name），邮箱与姓名从 userinfo 取；
 * 令牌端点用 client_secret_basic。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 繁忙的共享机器上容器首次握手可能超过默认 3 秒
            "spring.datasource.hikari.connection-timeout=30000",
            "shop.auth.staff-mode=PASSPORT",
            "shop.passport.client-id=shopping-admin",
            "shop.passport.client-secret=s3cret:with/odd chars",
            "shop.passport.redirect-uri=https://admin.example.test/api/admin/v1/auth/passport/callback",
            "shop.passport.post-logout-redirect-uri=https://admin.example.test/login",
            "shop.passport.console-url=https://passport.example.test"
        })
@ActiveProfiles({"web", "test"})
class PassportLoginIntegrationTest {

    static final String CLIENT_ID = "shopping-admin";
    static final String CLIENT_SECRET = "s3cret:with/odd chars";
    static final HttpServer IDP;
    static final RSAKey SIGNING;
    /** 下一次授权码换令牌时签发的 ID Token 声明与 userinfo 内容。 */
    static final AtomicReference<Plan> NEXT = new AtomicReference<>();
    /** 授权码换令牌请求（grant_type=authorization_code）。 */
    static final List<Recorded> CODE_EXCHANGES = new CopyOnWriteArrayList<>();
    /** 置位时令牌端点返回 503（Passport 不可用）。 */
    static volatile boolean tokenEndpointDown;

    static final Map<String, Map<String, Object>> USERINFO = new ConcurrentHashMap<>();
    static final AtomicInteger TOKENS = new AtomicInteger();
    static final AtomicReference<String> LAST_ID_TOKEN = new AtomicReference<>();

    record Plan(Map<String, Object> idClaims, Map<String, Object> userinfo) {}

    record Recorded(String authorization, String body) {}

    static {
        try {
            SIGNING = new RSAKeyGenerator(2048).keyID("pp-1").generate();
            IDP = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            IDP.createContext("/", PassportLoginIntegrationTest::handle);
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
                if (path.startsWith("/api/service/")) {
                    // 目录登记、外部 ID 回写：不在本测试关注范围，一律成功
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
        CODE_EXCHANGES.add(new Recorded(ex.getRequestHeaders().getFirst("Authorization"), body));
        if (tokenEndpointDown) {
            respond(ex, 503, "{\"error\":\"temporarily_unavailable\"}");
            return;
        }
        String expectedBasic = "Basic "
                + Base64.getEncoder()
                        .encodeToString((form(CLIENT_ID) + ":" + form(CLIENT_SECRET)).getBytes(StandardCharsets.UTF_8));
        if (!expectedBasic.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
            respond(ex, 401, "{\"error\":\"invalid_client\"}");
            return;
        }
        Plan plan = NEXT.getAndSet(null);
        if (plan == null) {
            respond(ex, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        try {
            Instant now = Instant.now();
            JWTClaimsSet.Builder b = new JWTClaimsSet.Builder()
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(600)));
            plan.idClaims().forEach(b::claim);
            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("pp-1").build(), b.build());
            jwt.sign(new RSASSASigner(SIGNING));
            String accessToken = "at-" + TOKENS.incrementAndGet();
            USERINFO.put(accessToken, plan.userinfo());
            LAST_ID_TOKEN.set(jwt.serialize());
            respond(
                    ex,
                    200,
                    "{\"access_token\":\"" + accessToken + "\",\"id_token\":\"" + jwt.serialize()
                            + "\",\"token_type\":\"Bearer\",\"expires_in\":300}");
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    static String form(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final java.util.Random RANDOM = new java.security.SecureRandom();

    @AfterAll
    static void stopIdp() {
        IDP.stop(0);
    }

    @DynamicPropertySource
    static void passport(DynamicPropertyRegistry r) {
        r.add("shop.passport.issuer", PassportLoginIntegrationTest::issuer);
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

    @Autowired
    StaffDirectoryApi directory;

    @Autowired
    SessionRepository<? extends Session> sessions;

    @BeforeEach
    void resetIdp() {
        clock.set(Instant.now());
        tokenEndpointDown = false;
        NEXT.set(null);
    }

    /** 每个浏览器一个来源 IP（经可信回环代理的 X-Forwarded-For；10/8 不在可信网段内），发起登录的按 IP 限频互不影响。 */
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

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals(name))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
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
                            .POST(HttpRequest.BodyPublishers.ofString(body))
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

    // ---------- 帮助方法 ----------

    static String sub() {
        return "sub-" + UUID.randomUUID();
    }

    static String email(String tag) {
        return tag + "-" + UUID.randomUUID().toString().substring(0, 8) + "@staff.test";
    }

    /** 发起登录，返回授权地址中的查询参数。 */
    Map<String, String> start(Browser b, String returnTo) throws Exception {
        String path = "/api/admin/v1/auth/passport/start"
                + (returnTo == null ? "" : "?return=" + URLEncoder.encode(returnTo, StandardCharsets.UTF_8));
        HttpResponse<String> r = b.get(path);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(302);
        String location = r.headers().firstValue("Location").orElseThrow();
        assertThat(location).startsWith(issuer() + "/oauth2/authorize?");
        Map<String, String> q = new HashMap<>();
        for (String kv : URI.create(location).getRawQuery().split("&")) {
            String[] p = kv.split("=", 2);
            q.put(p[0], URLDecoder.decode(p[1], StandardCharsets.UTF_8));
        }
        return q;
    }

    /** 合格的 ID Token 声明：强验证、刚登录、带本应用的 authz。 */
    static Map<String, Object> validClaims(String sub, String nonce, List<String> permissions) {
        Map<String, Object> authz = new LinkedHashMap<>();
        authz.put("app", "shopping");
        authz.put("scope", "platform");
        authz.put("roles", List.of("ops"));
        authz.put("permissions", permissions);
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("iss", issuer());
        c.put("aud", CLIENT_ID);
        c.put("sub", sub);
        c.put("nonce", nonce);
        c.put("auth_time", Instant.now().minusSeconds(60).getEpochSecond());
        c.put("amr", List.of("pwd", "otp"));
        c.put("acr", "urn:passport:acr:mfa");
        c.put("authz", authz);
        return c;
    }

    static Map<String, Object> userinfo(String sub, String email, String name) {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("sub", sub);
        u.put("email", email);
        u.put("name", name);
        return u;
    }

    /** 完整走一遍登录，ID Token 声明可由 tweak 改动；返回回调的 Location。 */
    String login(
            Browser b,
            String returnTo,
            String sub,
            String email,
            List<String> perms,
            Consumer<Map<String, Object>> tweak)
            throws Exception {
        Map<String, String> q = start(b, returnTo);
        Map<String, Object> claims = validClaims(sub, q.get("nonce"), perms);
        tweak.accept(claims);
        NEXT.set(new Plan(claims, userinfo(sub, email, "Staff " + sub.substring(4, 10))));
        HttpResponse<String> cb = b.get("/api/admin/v1/auth/passport/callback?code=c-" + UUID.randomUUID() + "&state="
                + URLEncoder.encode(q.get("state"), StandardCharsets.UTF_8));
        assertThat(cb.statusCode()).as(cb.body()).isEqualTo(302);
        return cb.headers().firstValue("Location").orElseThrow();
    }

    String login(Browser b, String sub, List<String> perms) throws Exception {
        return login(b, "/", sub, email("staff"), perms, c -> {});
    }

    String rejected(Consumer<Map<String, Object>> tweak) throws Exception {
        Browser b = new Browser();
        String location = login(b, "/", sub(), email("rej"), List.of("trade:order:read"), tweak);
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
        return location;
    }

    JsonNode session(Browser b) throws Exception {
        HttpResponse<String> s = b.get("/api/admin/v1/session");
        assertThat(s.statusCode()).as(s.body()).isEqualTo(200);
        return JSON.readTree(s.body());
    }

    Map<String, Object> account(String sub) {
        return jdbc.sql("SELECT * FROM admin_account WHERE idp_subject = :s")
                .param("s", sub)
                .query()
                .singleRow();
    }

    // ---------- 用例 ----------

    @Test
    void fullLoginBuildsSessionWithPassportPermissions() throws Exception {
        Browser b = new Browser();
        String sub = sub();
        String mail = email("full");
        Map<String, String> q = start(b, "/orders?status=PAID");
        assertThat(q)
                .containsEntry("response_type", "code")
                .containsEntry("client_id", CLIENT_ID)
                .containsEntry("redirect_uri", "https://admin.example.test/api/admin/v1/auth/passport/callback")
                .containsEntry("scope", "openid profile email permissions")
                .containsEntry("max_age", "43200")
                .containsEntry("code_challenge_method", "S256")
                .containsKeys("state", "nonce", "code_challenge");

        NEXT.set(new Plan(
                validClaims(sub, q.get("nonce"), List.of("trade:order:read", "product:spu:read")),
                userinfo(sub, mail, "Full Login")));
        HttpResponse<String> cb = b.get("/api/admin/v1/auth/passport/callback?code=c1&state=" + q.get("state"));
        assertThat(cb.statusCode()).isEqualTo(302);
        assertThat(cb.headers().firstValue("Location").orElseThrow()).isEqualTo("/orders?status=PAID");

        // 客户端认证用 client_secret_basic，密钥不进表单；带 PKCE verifier
        Recorded exchange = CODE_EXCHANGES.getLast();
        assertThat(exchange.authorization()).startsWith("Basic ");
        assertThat(exchange.body())
                .contains("grant_type=authorization_code")
                .contains("code=c1")
                .contains("code_verifier=")
                .doesNotContain("client_secret");

        JsonNode s = session(b);
        assertThat(JSON.convertValue(s.get("permissions"), List.class))
                .containsExactly("product:spu:read", "trade:order:read");
        assertThat(s.get("displayName").asString()).isEqualTo("Full Login");
        assertThat(s.get("sellerId").asString()).isEqualTo("1");
        assertThat(s.get("authMode").asString()).isEqualTo("PASSPORT");
        assertThat(s.get("breakGlass").asBoolean()).isFalse();
        Map<String, Object> row = account(sub);
        assertThat(s.get("staffId").asString()).isEqualTo(String.valueOf(row.get("id")));
        assertThat(row.get("login_email")).isEqualTo(mail);
        assertThat(b.cookies.getCookieStore().getCookies())
                .anyMatch(c -> c.getName().equals("SHOP_ADMIN_SID"));
    }

    /**
     * 变更 5-#788（2026-11-28 staging 走查）：在 Passport 新建的员工本地没有角色，按权限找员工的地方（B2B 可转交名单等）找不到人。
     * 登录时记下令牌的权限快照，员工目录按快照给权限；对账发现角色变化（删会话后 acknowledge）快照置空，待重新登录。
     */
    @Test
    void loginRecordsPermissionSnapshotUsedByStaffDirectory(
            @Autowired com.yuanyuan.user.api.AdminAccountApi accounts,
            @Autowired com.yuanyuan.b2b.api.AssignRuleApi b2bRules)
            throws Exception {
        String sub = sub();
        login(new Browser(), sub, List.of("b2b:opportunity", "trade:order:read"));
        long id = ((Number) account(sub).get("id")).longValue();

        var view = accounts.getAccount(id);
        assertThat(view.roles()).singleElement().satisfies(r -> {
            assertThat(r.permissions()).containsExactlyInAnyOrder("b2b:opportunity", "trade:order:read");
            assertThat(r.preset()).isFalse();
        });
        assertThat(b2bRules.assignableStaff()).anyMatch(s -> s.staffId() == id);
        assertThat(account(sub).get("passport_permissions_at")).isNotNull();

        // Passport 侧改了角色、对账删会话后 acknowledge：快照置空，不再出现在可转交名单（也不回落到本地角色）
        directory.acknowledgeAccess(new com.yuanyuan.user.api.PassportApi.PassportMember(
                sub, "u", "x@example.test", "X", true, "ACTIVE", String.valueOf(id), List.of("ops"), clock.instant()));
        assertThat(accounts.getAccount(id).roles())
                .singleElement()
                .satisfies(r -> assertThat(r.permissions()).isEmpty());
        assertThat(b2bRules.assignableStaff()).noneMatch(s -> s.staffId() == id);

        // 重新登录：按新令牌重写
        login(new Browser(), sub, List.of("b2b:opportunity-lead"));
        assertThat(accounts.getAccount(id).roles())
                .singleElement()
                .satisfies(r -> assertThat(r.permissions()).containsExactly("b2b:opportunity-lead"));
        assertThat(b2bRules.assignableStaff()).anyMatch(s -> s.staffId() == id && s.lead());
    }

    /**
     * 变更 iteration-5 #803：PASSPORT 模式下后台只读查看本应用的员工与角色。员工列表、角色列表、权限点目录三个读接口另接受 Passport 的
     * passport:members:manage / passport:roles:manage；邮箱掩码；应急账号一节与全部写接口仍只认 system:account / system:role。
     */
    @Test
    void passportMemberAdminsCanReadStaffAndRolesButNotWrite() throws Exception {
        String sub = sub();
        String mail = email("ro");
        Browser members = new Browser();
        login(members, "/", sub, mail, List.of("passport:members:manage", "passport:roles:manage"), c -> {});

        HttpResponse<String> list = members.get("/api/admin/v1/system/accounts?size=100");
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        long id = ((Number) account(sub).get("id")).longValue();
        JsonNode me = null;
        for (JsonNode a : JSON.readTree(list.body()).get("items")) {
            if (a.get("accountId").asString().equals(String.valueOf(id))) {
                me = a;
            }
        }
        assertThat(me).as(list.body()).isNotNull();
        assertThat(me.get("loginEmail").asString())
                .isEqualTo(com.yuanyuan.common.pii.PiiMasker.maskEmail(mail))
                .isNotEqualTo(mail);
        assertThat(list.body()).doesNotContain(mail);
        // 权限快照仍按 Passport 令牌（变更 5-#788），前端据此对照本地角色显示中文名
        assertThat(JSON.convertValue(me.get("roles").get(0).get("permissions"), List.class))
                .containsExactlyInAnyOrder("passport:members:manage", "passport:roles:manage");

        assertThat(members.get("/api/admin/v1/system/roles").statusCode()).isEqualTo(200);
        assertThat(members.get("/api/admin/v1/system/permissions").statusCode()).isEqualTo(200);
        // 应急账号一节、写接口：不放行（写接口在权限检查就被拒，不到 409）
        assertThat(members.get("/api/admin/v1/system/accounts/break-glass").statusCode())
                .isEqualTo(403);
        assertThat(members.post(
                                "/api/admin/v1/system/accounts",
                                "{\"loginEmail\":\"x@staff.test\",\"name\":\"X\",\"roleIds\":[]}")
                        .statusCode())
                .isEqualTo(403);
        assertThat(members.post("/api/admin/v1/system/roles", "{\"name\":\"R\",\"permissions\":[]}")
                        .statusCode())
                .isEqualTo(403);
        assertThat(members.post("/api/admin/v1/system/accounts/" + id + "/disable", "")
                        .statusCode())
                .isEqualTo(403);

        // 只有角色管理权限：能看角色与权限点，看不到员工列表
        Browser rolesOnly = new Browser();
        login(rolesOnly, sub(), List.of("passport:roles:manage"));
        assertThat(rolesOnly.get("/api/admin/v1/system/roles").statusCode()).isEqualTo(200);
        assertThat(rolesOnly.get("/api/admin/v1/system/permissions").statusCode())
                .isEqualTo(200);
        assertThat(rolesOnly.get("/api/admin/v1/system/accounts").statusCode()).isEqualTo(403);

        // 普通员工：都看不到
        Browser plain = new Browser();
        login(plain, sub(), List.of("trade:order:read"));
        assertThat(plain.get("/api/admin/v1/system/accounts").statusCode()).isEqualTo(403);
        assertThat(plain.get("/api/admin/v1/system/roles").statusCode()).isEqualTo(403);
        assertThat(plain.get("/api/admin/v1/system/permissions").statusCode()).isEqualTo(403);
    }

    @Test
    void starPermissionGrantsEverything() throws Exception {
        Browser all = new Browser();
        assertThat(login(all, sub(), List.of("*"))).isEqualTo("/");
        HttpResponse<String> orders = all.get("/api/admin/v1/orders");
        assertThat(orders.statusCode()).as(orders.body()).isEqualTo(200);

        // 对照：没有该权限点的员工被拒
        Browser narrow = new Browser();
        login(narrow, sub(), List.of("product:spu:read"));
        assertThat(narrow.get("/api/admin/v1/orders").statusCode()).isEqualTo(403);
    }

    /**
     * 2026-11-28 staging：Passport 对非成员（requireMembership）回 error=access_denied，后台曾笼统显示“凭证无效”，
     * 再点登录又被拒、看起来像死循环。改为 not_member（页面提示无权并给出去 Passport 切换账号的入口）；其他错误仍是 token_invalid。
     */
    @Test
    void accessDeniedFromPassportIsReportedAsNotMember() throws Exception {
        Browser b = new Browser();
        Map<String, String> q = start(b, "/");
        assertThat(b.get("/api/admin/v1/auth/passport/callback?error=access_denied&state=" + q.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/login?error=not_member");
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);

        Browser other = new Browser();
        Map<String, String> q2 = start(other, "/");
        assertThat(other.get("/api/admin/v1/auth/passport/callback?error=server_error&state=" + q2.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/login?error=token_invalid");
    }

    @Test
    void stateIsSingleUse() throws Exception {
        Browser b = new Browser();
        String sub = sub();
        Map<String, String> q = start(b, "/");
        NEXT.set(new Plan(validClaims(sub, q.get("nonce"), List.of("*")), userinfo(sub, email("once"), "Once")));
        String callback = "/api/admin/v1/auth/passport/callback?code=c2&state=" + q.get("state");
        assertThat(b.get(callback).headers().firstValue("Location").orElseThrow())
                .isEqualTo("/");

        Browser replay = new Browser();
        NEXT.set(new Plan(validClaims(sub, q.get("nonce"), List.of("*")), userinfo(sub, email("once"), "Once")));
        assertThat(replay.get(callback).headers().firstValue("Location").orElseThrow())
                .isEqualTo("/login?error=state_invalid");
        assertThat(replay.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
        assertThat(new Browser()
                        .get("/api/admin/v1/auth/passport/callback?code=c3&state=forged")
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/login?error=state_invalid");
    }

    @Test
    void nonceMismatchRejected() throws Exception {
        assertThat(rejected(c -> c.put("nonce", "not-the-nonce"))).isEqualTo("/login?error=token_invalid");
    }

    @Test
    void wrongAudienceRejected() throws Exception {
        assertThat(rejected(c -> c.put("aud", "another-client"))).isEqualTo("/login?error=token_invalid");
    }

    @Test
    void wrongIssuerRejected() throws Exception {
        assertThat(rejected(c -> c.put("iss", "https://evil.example.test"))).isEqualTo("/login?error=token_invalid");
    }

    @Test
    void secondFactorIsLeftToPassport() throws Exception {
        // 要不要二次验证由 Passport 按客户端决定：没做二次验证或不带 acr 的合格令牌照常登录（变更 5-#1050）
        List<Consumer<Map<String, Object>>> tweaks = List.of(
                c -> {
                    c.put("acr", "urn:passport:acr:basic");
                    c.put("amr", List.of("pwd"));
                },
                c -> {
                    c.remove("acr");
                    c.remove("amr");
                });
        for (Consumer<Map<String, Object>> tweak : tweaks) {
            Browser b = new Browser();
            assertThat(login(b, "/", sub(), email("basic"), List.of("trade:order:read"), tweak))
                    .isEqualTo("/");
            session(b);
        }
    }

    @Test
    void authTimeOlderThan12hRejected() throws Exception {
        long stale = Instant.now().minus(Duration.ofHours(12)).minusSeconds(120).getEpochSecond();
        assertThat(rejected(c -> c.put("auth_time", stale))).isEqualTo("/login?error=token_invalid");
        assertThat(rejected(c -> c.remove("auth_time"))).isEqualTo("/login?error=token_invalid");
    }

    @Test
    void missingAuthzRejectedAsNotMember() throws Exception {
        assertThat(rejected(c -> c.remove("authz"))).isEqualTo("/login?error=not_member");
        assertThat(rejected(
                        c -> c.put("authz", Map.of("app", "other", "scope", "platform", "permissions", List.of("*")))))
                .isEqualTo("/login?error=not_member");
        assertThat(rejected(
                        c -> c.put("authz", Map.of("app", "shopping", "scope", "org:x", "permissions", List.of("*")))))
                .isEqualTo("/login?error=not_member");
    }

    @Test
    void absoluteExpiryIsAuthTimePlus12h() throws Exception {
        Browser b = new Browser();
        long elevenHoursAgo = Instant.now().minus(Duration.ofHours(11)).getEpochSecond();
        assertThat(login(b, "/", sub(), email("abs"), List.of("*"), c -> c.put("auth_time", elevenHoursAgo)))
                .isEqualTo("/");
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(58));
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(200);
        clock.advance(Duration.ofMinutes(3));
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
    }

    @Test
    void openRedirectReturnFallsBackToRoot() throws Exception {
        for (String evil : List.of("//evil.com", "https://evil.com", "/\\evil", "evil.com", "/ space")) {
            Browser b = new Browser();
            assertThat(login(b, evil, sub(), email("redir"), List.of("*"), c -> {}))
                    .as(evil)
                    .isEqualTo("/");
        }
    }

    @Test
    void disabledShadowAccountRejected() throws Exception {
        String sub = sub();
        String mail = email("dis");
        assertThat(login(new Browser(), "/", sub, mail, List.of("*"), c -> {})).isEqualTo("/");
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE idp_subject = :s")
                .param("s", sub)
                .update();

        Browser b = new Browser();
        assertThat(login(b, "/", sub, mail, List.of("*"), c -> {})).isEqualTo("/login?error=account_disabled");
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
    }

    @Test
    void subjectConflictRejectedWithoutTouchingTheOtherAccount() throws Exception {
        String mail = email("conflict");
        String owner = sub();
        long ownerId = directory.resolveForLogin(owner, mail, "Owner").accountId();

        Browser b = new Browser();
        assertThat(login(b, "/", sub(), mail, List.of("*"), c -> {})).isEqualTo("/login?error=account_disabled");
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
        assertThat(account(owner).get("id")).isEqualTo(ownerId);
    }

    @Test
    void loginRefreshesShadowEmailAndName() throws Exception {
        String sub = sub();
        login(new Browser(), "/", sub, email("old"), List.of("*"), c -> {});
        String renamed = email("new");
        Browser b = new Browser();
        Map<String, String> q = start(b, "/");
        NEXT.set(new Plan(validClaims(sub, q.get("nonce"), List.of("*")), userinfo(sub, renamed, "Renamed Staff")));
        assertThat(b.get("/api/admin/v1/auth/passport/callback?code=c4&state=" + q.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/");
        Map<String, Object> row = account(sub);
        assertThat(row.get("login_email")).isEqualTo(renamed);
        assertThat(row.get("name")).isEqualTo("Renamed Staff");
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(session(b).get("displayName").asString()).isEqualTo("Renamed Staff");
    }

    @Test
    void userinfoSubjectMismatchRejected() throws Exception {
        Browser b = new Browser();
        String sub = sub();
        Map<String, String> q = start(b, "/");
        NEXT.set(new Plan(validClaims(sub, q.get("nonce"), List.of("*")), userinfo(sub(), email("mm"), "Other")));
        assertThat(b.get("/api/admin/v1/auth/passport/callback?code=c5&state=" + q.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/login?error=token_invalid");
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
    }

    @Test
    void passportDownRedirectsAsUnavailable() throws Exception {
        tokenEndpointDown = true;
        assertThat(rejected(c -> {})).isEqualTo("/login?error=passport_unavailable");
    }

    @Test
    void idpErrorResponseRejected() throws Exception {
        Browser b = new Browser();
        Map<String, String> q = start(b, "/");
        assertThat(b.get("/api/admin/v1/auth/passport/callback?error=server_error&state=" + q.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/login?error=token_invalid");
    }

    /** Passport 对非本应用成员回 access_denied：提示没有访问权限（变更 5-#796），不再当作凭证无效。 */
    @Test
    void idpAccessDeniedMapsToNotMember() throws Exception {
        Browser b = new Browser();
        Map<String, String> q = start(b, "/");
        assertThat(b.get("/api/admin/v1/auth/passport/callback?error=access_denied&state=" + q.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/login?error=not_member");
    }

    @Test
    void localLoginEndpoints404InPassportMode() throws Exception {
        Browser anon = new Browser();
        assertThat(anon.post("/api/admin/v1/auth/login", "{\"email\":\"admin@example.test\",\"password\":\"x\"}")
                        .statusCode())
                .isEqualTo(404);
        assertThat(anon.post("/api/admin/v1/auth/mfa/enroll", "{\"enrollToken\":\"t\",\"totp\":\"000000\"}")
                        .statusCode())
                .isEqualTo(404);
        Browser staff = new Browser();
        login(staff, sub(), List.of("*"));
        assertThat(staff.post(
                                "/api/admin/v1/auth/password",
                                "{\"currentPassword\":\"Old-Password-1\",\"newPassword\":\"New-Password-12\"}")
                        .statusCode())
                .isEqualTo(404);
    }

    @Test
    void authConfigIsPublic() throws Exception {
        HttpResponse<String> r = new Browser().get("/api/admin/v1/auth/config");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        JsonNode c = JSON.readTree(r.body());
        assertThat(c.get("mode").asString()).isEqualTo("PASSPORT");
        assertThat(c.get("breakGlass").asBoolean()).isFalse();
        assertThat(c.get("consoleUrl").asString()).isEqualTo("https://passport.example.test");
    }

    @Test
    void loginIsAudited() throws Exception {
        String sub = sub();
        login(new Browser(), sub, List.of("*"));
        Object id = account(sub).get("id");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'system:auth:login'"
                                + " AND account_type = 'ADMIN' AND account_id = :id")
                        .param("id", id)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
    }

    @Test
    void logoutReturnsEndSessionUrlAndClearsSession() throws Exception {
        Browser b = new Browser();
        String sub = sub();
        login(b, sub, List.of("*"));
        String idToken = LAST_ID_TOKEN.get();
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(200);

        HttpResponse<String> out = b.post("/api/admin/v1/auth/passport/logout", "{}");
        assertThat(out.statusCode()).as(out.body()).isEqualTo(200);
        String url = JSON.readTree(out.body()).get("endSessionUrl").asString();
        assertThat(url).startsWith(issuer() + "/connect/logout?");
        Map<String, String> q = new HashMap<>();
        for (String kv : URI.create(url).getRawQuery().split("&")) {
            String[] p = kv.split("=", 2);
            q.put(p[0], URLDecoder.decode(p[1], StandardCharsets.UTF_8));
        }
        assertThat(q)
                .containsEntry("id_token_hint", idToken)
                .containsEntry("post_logout_redirect_uri", "https://admin.example.test/login");
        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
        Object id = account(sub).get("id");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action = 'system:auth:logout' AND account_id = :id")
                        .param("id", id)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        // 未登录时不能调用
        assertThat(new Browser()
                        .post("/api/admin/v1/auth/passport/logout", "{}")
                        .statusCode())
                .isEqualTo(401);
    }

    // ---------- 复核修正（浏览器绑定、会话轮换、email_verified、限频） ----------

    @Test
    void stateFromAnotherBrowserRejected() throws Exception {
        Browser victim = new Browser();
        Browser attacker = new Browser();
        String sub = sub();
        Map<String, String> q = start(attacker, "/");
        // 绑定 Cookie：只发往回调路径、HttpOnly
        java.net.HttpCookie binding = attacker.cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("SHOP_ADMIN_OIDC"))
                .findFirst()
                .orElseThrow();
        assertThat(binding.getPath()).isEqualTo("/api/admin/v1/auth/passport/callback");
        assertThat(binding.isHttpOnly()).isTrue();

        // 受害者的浏览器被诱导打开攻击者的回调链接：没有（或不同的）绑定 Cookie
        NEXT.set(new Plan(validClaims(sub, q.get("nonce"), List.of("*")), userinfo(sub, email("csrf"), "Csrf")));
        assertThat(victim.get("/api/admin/v1/auth/passport/callback?code=c6&state=" + q.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/login?error=state_invalid");
        assertThat(victim.get("/api/admin/v1/session").statusCode()).isEqualTo(401);

        // 同一浏览器正常完成后，绑定 Cookie 被清除
        Browser b = new Browser();
        login(b, sub(), List.of("*"));
        assertThat(b.cookie("SHOP_ADMIN_OIDC")).isNull();
    }

    @Test
    void previousSessionStateDoesNotCarryOver() throws Exception {
        Browser b = new Browser();
        String sub = sub();
        login(b, sub, List.of("*"));
        String oldSid = new String(Base64.getDecoder().decode(b.cookie("SHOP_ADMIN_SID")), StandardCharsets.UTF_8);
        markStale(oldSid);
        JsonNode before = session(b);
        assertThat(before.get("mustChangePassword").asBoolean()).isTrue();
        assertThat(before.get("breakGlass").asBoolean()).isTrue();
        Object id = account(sub).get("id");
        Long oldAuthSession = jdbc.sql(
                        "SELECT id FROM auth_session WHERE account_type = 'ADMIN' AND account_id = :id AND revoked_at IS NULL")
                .param("id", id)
                .query(Long.class)
                .single();

        login(b, sub, List.of("*"));
        JsonNode after = session(b);
        assertThat(after.get("mustChangePassword").asBoolean()).isFalse();
        assertThat(after.get("breakGlass").asBoolean()).isFalse();
        assertThat(new String(Base64.getDecoder().decode(b.cookie("SHOP_ADMIN_SID")), StandardCharsets.UTF_8))
                .isNotEqualTo(oldSid);
        assertThat(sessions.findById(oldSid)).isNull();
        assertThat(jdbc.sql("SELECT revoked_at IS NOT NULL FROM auth_session WHERE id = :id")
                        .param("id", oldAuthSession)
                        .query(Boolean.class)
                        .single())
                .isTrue();
    }

    @Test
    void localSessionFromBeforeTheSwitchIsRevoked() throws Exception {
        // I3：切到 PASSPORT 之前建的本地会话（登录方式为 LOCAL 或没有该属性）不能带着本地角色权限继续用
        Browser b = new Browser();
        String sub = sub();
        login(b, sub, List.of("*"));
        String sid = new String(Base64.getDecoder().decode(b.cookie("SHOP_ADMIN_SID")), StandardCharsets.UTF_8);
        Object id = account(sub).get("id");
        Long authSession = jdbc.sql(
                        "SELECT id FROM auth_session WHERE account_type = 'ADMIN' AND account_id = :id AND revoked_at IS NULL")
                .param("id", id)
                .query(Long.class)
                .single();
        asPreSwitchLocalSession(sessions, sid);

        assertThat(b.get("/api/admin/v1/session").statusCode()).isEqualTo(401);
        assertThat(sessions.findById(sid)).isNull();
        assertThat(jdbc.sql("SELECT revoked_at IS NOT NULL FROM auth_session WHERE id = :id")
                        .param("id", authSession)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        // 公开接口照常（登录页要读 /auth/config）
        assertThat(b.get("/api/admin/v1/auth/config").statusCode()).isEqualTo(200);
    }

    @Test
    void loginRecordsTheRoleFingerprintBaseline() throws Exception {
        // I7：登录时按 ID Token 的 authz.roles 记下指纹基线，对账据此发现之后的角色变更
        Browser b = new Browser();
        String sub = sub();
        login(b, sub, List.of("trade:order:read"));
        assertThat(account(sub).get("passport_access_fp")).isNotNull();
    }

    static <S extends Session> void asPreSwitchLocalSession(SessionRepository<S> repo, String sid) {
        S s = repo.findById(sid);
        s.removeAttribute("shop.authMode");
        repo.save(s);
    }

    /** 直接在会话存储里放旧会话残留的属性（PASSPORT 模式下没有本地登录可产生它们）。 */
    void markStale(String sid) {
        save(sessions, sid);
    }

    static <S extends Session> void save(SessionRepository<S> repo, String sid) {
        S s = repo.findById(sid);
        s.setAttribute("shop.mustChangePassword", Boolean.TRUE);
        s.setAttribute("shop.breakGlass", Boolean.TRUE);
        repo.save(s);
    }

    @Test
    void unverifiedEmailIsNotUsedForLinkingOrCreating() throws Exception {
        // 新主体：无法建影子账号
        String sub = sub();
        String mail = email("unverified");
        Browser b = new Browser();
        Map<String, String> q = start(b, "/");
        Map<String, Object> info = userinfo(sub, mail, "Unverified");
        info.put("email_verified", false);
        NEXT.set(new Plan(validClaims(sub, q.get("nonce"), List.of("*")), info));
        assertThat(b.get("/api/admin/v1/auth/passport/callback?code=c7&state=" + q.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/login?error=account_disabled");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM admin_account WHERE idp_subject = :s OR login_email = :e")
                        .param("s", sub)
                        .param("e", mail)
                        .query(Long.class)
                        .single())
                .isZero();

        // 已有影子账号：照常登录，但不用未验证的新邮箱
        String known = sub();
        String original = email("known");
        login(new Browser(), "/", known, original, List.of("*"), c -> {});
        Browser again = new Browser();
        Map<String, String> q2 = start(again, "/");
        Map<String, Object> info2 = userinfo(known, email("changed"), "Known");
        info2.put("email_verified", "false");
        NEXT.set(new Plan(validClaims(known, q2.get("nonce"), List.of("*")), info2));
        assertThat(again.get("/api/admin/v1/auth/passport/callback?code=c8&state=" + q2.get("state"))
                        .headers()
                        .firstValue("Location")
                        .orElseThrow())
                .isEqualTo("/");
        assertThat(account(known).get("login_email")).isEqualTo(original);
    }

    @Test
    void startIsRateLimitedPerIp() throws Exception {
        Browser b = new Browser();
        for (int i = 0; i < 30; i++) {
            assertThat(b.get("/api/admin/v1/auth/passport/start").statusCode()).isEqualTo(302);
        }
        // start 是整页跳转：超限回登录页显示说明（而不是浏览器里的 429 原始响应），不写授权状态、不下发绑定 Cookie
        HttpResponse<String> limited = b.get("/api/admin/v1/auth/passport/start");
        assertThat(limited.statusCode()).isEqualTo(302);
        assertThat(limited.headers().firstValue("Location").orElseThrow()).isEqualTo("/login?error=rate_limited");
        assertThat(limited.headers().allValues("Set-Cookie")).noneMatch(c -> c.startsWith("SHOP_ADMIN_OIDC="));
        // 其他来源不受影响
        assertThat(new Browser().get("/api/admin/v1/auth/passport/start").statusCode())
                .isEqualTo(302);
    }
}
