package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.B2bContactOnly;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.common.web.auth.StaffOnly;
import com.yuanyuan.web.b2b.EdgeClient;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * B2B 步 2 T1：站点接口底座（真实 HTTP）——边缘密钥、来源 IP、会话隔离、CSRF 与 Origin、中英文、/config。
 * 登录与写接口由后续任务加入，这里用只在本测试上下文注册的探针接口建各类会话。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.edge-keys=" + B2bWebHttpIntegrationTest.EDGE_A + "," + B2bWebHttpIntegrationTest.EDGE_B,
            "shop.b2b.allowed-origins=" + B2bWebHttpIntegrationTest.SITE
        })
@ActiveProfiles({"web", "test"})
class B2bWebHttpIntegrationTest {

    static final String EDGE_A = "edge-a-edge-a-edge-a-edge-a-edge-a";
    static final String EDGE_B = "edge-b-edge-b-edge-b-edge-b-edge-b";
    static final String SITE = "https://site.example.test";
    static final String B2B = "/api/b2b/v1";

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
        Probe b2bProbe() {
            return new Probe();
        }
    }

    @TestComponent
    @RestController
    static class Probe {

        @PostMapping("/api/b2b/v1/it-probe/login")
        String contact(HttpServletRequest http) {
            return login(http, SessionPrincipal.B2B_CONTACT);
        }

        @PostMapping("/api/buyer/v1/it-probe/login")
        String buyer(HttpServletRequest http) {
            return login(http, SessionPrincipal.BUYER);
        }

        @PublicEndpoint
        @PostMapping("/api/admin/v1/it-probe/login")
        String staff(HttpServletRequest http) {
            return login(http, SessionPrincipal.ADMIN);
        }

        @GetMapping("/api/b2b/v1/it-probe/whoami")
        String whoami(HttpServletRequest http) {
            return Auth.current(http).map(SessionPrincipal::accountType).orElse("-");
        }

        @B2bContactOnly
        @GetMapping("/api/b2b/v1/it-probe/mine")
        String mine(HttpServletRequest http) {
            return "contact " + Auth.b2bContact(http).accountId();
        }

        @BuyerOnly
        @GetMapping("/api/buyer/v1/it-probe/mine")
        String buyerMine() {
            return "buyer";
        }

        @StaffOnly
        @GetMapping("/api/admin/v1/it-probe/mine")
        String staffMine() {
            return "staff";
        }

        @GetMapping("/api/b2b/v1/it-probe/ip")
        String ip(HttpServletRequest http) {
            return EdgeClient.ip(http);
        }

        private static String login(HttpServletRequest http, String type) {
            SessionLogin.rotate(http, Duration.ofMinutes(5));
            Instant now = Instant.now();
            SessionLogin.bind(
                    http,
                    new SessionPrincipal(type, 5, null, "Probe", Set.of("*"), now, now.plusSeconds(3600), 987654321L));
            return type;
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    com.yuanyuan.config.application.DbFeatureFlags flags;

    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> send(String method, String path, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        for (int i = 0; i + 1 < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 带正确密钥的读。 */
    HttpResponse<String> get(String path, String... headers) throws Exception {
        return send("GET", path, with(headers, "X-Edge-Key", EDGE_A));
    }

    static String[] with(String[] headers, String... more) {
        String[] all = java.util.Arrays.copyOf(headers, headers.length + more.length);
        System.arraycopy(more, 0, all, headers.length, more.length);
        return all;
    }

    static String setCookie(HttpResponse<String> r, String name) {
        return r.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith(name + "="))
                .findFirst()
                .orElse(null);
    }

    static String value(String setCookie) {
        return setCookie.substring(setCookie.indexOf('=') + 1, setCookie.indexOf(';'));
    }

    /** 在某个区域登录，返回会话 Cookie 的值。 */
    String login(String area, String cookie) throws Exception {
        HttpResponse<String> r = send(
                "POST",
                area + "/it-probe/login",
                "X-Edge-Key",
                EDGE_A,
                "Origin",
                SITE,
                "Cookie",
                "XSRF-TOKEN=t",
                "X-XSRF-TOKEN",
                "t");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String set = setCookie(r, cookie);
        assertThat(set).as("%s 应下发 %s", area, cookie).isNotNull();
        return value(set);
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    // ---------------------------------------------------------------- 边缘密钥

    @Test
    void onlyRequestsWithAnEdgeKeyReachTheEndpointsWhateverTheSpelling() throws Exception {
        for (String path : List.of(
                "/api/b2b/v1/config",
                "/api/b2b;x/v1/config",
                "/api;x=1/b2b/v1/config",
                "/api/%622b/v1/config",
                "//api/b2b/v1/config",
                "/api//b2b/v1/config",
                "/x/../api/b2b/v1/config",
                "/api/x/%2e%2e/b2b/v1/config")) {
            for (String[] headers : List.of(
                    new String[0], new String[] {"X-Edge-Key", "wrong"}, new String[] {"X-Edge-Key", EDGE_A + "x"})) {
                HttpResponse<String> r = send("GET", path, headers);
                assertThat(r.statusCode()).as(path).isBetween(400, 499);
                assertThat(r.body()).as(path).doesNotContain("consentVersion");
            }
        }
        assertThat(send("GET", B2B + "/config").statusCode()).isEqualTo(404);
        assertThat(body(send("GET", B2B + "/config")).get("code").asString()).isEqualTo("COMMON_NOT_FOUND");
        // 轮换：两把都能用；分号与编码写法路由到同一个控制器
        for (String key : List.of(EDGE_A, EDGE_B)) {
            for (String path : List.of("/api/b2b/v1/config", "/api/b2b;x/v1/config", "/api/%622b/v1/config")) {
                assertThat(send("GET", path, "X-Edge-Key", key).statusCode())
                        .as(path)
                        .isEqualTo(200);
            }
        }
        // 排在 CSRF 之前：没有密钥的写是 404 而不是 403，也不下发令牌；被拒的响应同样带安全头
        HttpResponse<String> write = send("POST", B2B + "/it-probe/login");
        assertThat(write.statusCode()).isEqualTo(404);
        assertThat(write.headers().allValues("Set-Cookie")).isEmpty();
        assertThat(write.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
    }

    @Test
    void clientIpHeaderIsTrustedOnlyBehindTheKey() throws Exception {
        assertThat(get(B2B + "/it-probe/ip", "X-Edge-Client-IP", "203.0.113.7").body())
                .isEqualTo("203.0.113.7");
        String direct = get(B2B + "/it-probe/ip").body();
        assertThat(direct).isNotBlank();
        assertThat(get(B2B + "/it-probe/ip", "X-Edge-Client-IP", "evil.example.test")
                        .body())
                .isEqualTo(direct);
        assertThat(send("GET", B2B + "/it-probe/ip", "X-Edge-Client-IP", "203.0.113.7")
                        .statusCode())
                .isEqualTo(404);
    }

    // ---------------------------------------------------------------- 会话隔离

    @Test
    void sessionsOfTheThreeAreasAreNotInterchangeable() throws Exception {
        // 带会话的请求核对联系人是 ACTIVE（步 2 T6），探针登录的 5 号须存在
        jdbc.sql("INSERT INTO b2b_contact (id, company_id, language, status, last_activity_at, created_at, updated_at)"
                        + " VALUES (5, 1, 'en', 'ACTIVE', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        String contact = login(B2B, "SHOP_B2B_SID");
        String buyer = login("/api/buyer/v1", "SHOP_SID");
        String staff = login("/api/admin/v1", "SHOP_ADMIN_SID");

        assertThat(get(B2B + "/it-probe/mine", "Cookie", "SHOP_B2B_SID=" + contact)
                        .body())
                .isEqualTo("contact 5");
        // 会话值换个 Cookie 名确实能读到（同一个 Redis），但身份类型不对 → 401
        assertThat(get(B2B + "/it-probe/whoami", "Cookie", "SHOP_B2B_SID=" + buyer)
                        .body())
                .isEqualTo("BUYER");
        assertThat(get(B2B + "/it-probe/whoami", "Cookie", "SHOP_B2B_SID=" + staff)
                        .body())
                .isEqualTo("ADMIN");
        for (String path :
                List.of("/api/b2b/v1/it-probe/mine", "/api/b2b;x/v1/it-probe/mine", "/api/%622b/v1/it-probe/mine")) {
            for (String cookie : List.of(
                    "SHOP_B2B_SID=" + buyer,
                    "SHOP_B2B_SID=" + staff,
                    "SHOP_SID=" + contact,
                    "SHOP_ADMIN_SID=" + contact,
                    "SHOP_SID=" + buyer,
                    "SHOP_ADMIN_SID=" + staff)) {
                assertThat(get(path, "Cookie", cookie).statusCode())
                        .as(path + " " + cookie.substring(0, cookie.indexOf('=')))
                        .isEqualTo(401);
            }
        }
        assertThat(send("GET", "/api/admin/v1/it-probe/mine", "Cookie", "SHOP_ADMIN_SID=" + contact)
                        .statusCode())
                .isEqualTo(401);
        assertThat(send("GET", "/api/buyer/v1/it-probe/mine", "Cookie", "SHOP_SID=" + contact)
                        .statusCode())
                .isEqualTo(401);
        for (String cookie : List.of("SHOP_SID=", "SHOP_B2B_SID=", "SHOP_ADMIN_SID=")) {
            assertThat(send("GET", "/api/buyer/v1/it-probe/mine", "Cookie", cookie + contact)
                            .statusCode())
                    .isEqualTo(401);
            assertThat(send("GET", "/api/admin/v1/it-probe/mine", "Cookie", cookie + contact)
                            .statusCode())
                    .isEqualTo(401);
        }
    }

    // ---------------------------------------------------------------- CSRF 与 Origin

    @Test
    void anonymousWritesNeedTokenAndOrigin() throws Exception {
        String path = B2B + "/it-probe/login";
        for (String spelling : List.of(path, "/api/b2b;x/v1/it-probe/login", "/api/%622b/v1/it-probe/login")) {
            HttpResponse<String> noToken = send("POST", spelling, "X-Edge-Key", EDGE_A, "Origin", SITE);
            assertThat(noToken.statusCode()).as(spelling).isEqualTo(403);
            assertThat(setCookie(noToken, "XSRF-TOKEN")).isNotNull();
            for (String[] origin : List.of(
                    new String[0], new String[] {"Origin", "https://evil.test"}, new String[] {"Origin", "null"})) {
                HttpResponse<String> r = send(
                        "POST",
                        spelling,
                        with(origin, "X-Edge-Key", EDGE_A, "Cookie", "XSRF-TOKEN=t", "X-XSRF-TOKEN", "t"));
                assertThat(r.statusCode()).as(spelling).isEqualTo(403);
                assertThat(setCookie(r, "SHOP_B2B_SID")).isNull();
            }
        }
        login(B2B, "SHOP_B2B_SID");
    }

    // ---------------------------------------------------------------- 语言

    @Test
    void messagesFollowAcceptLanguage() throws Exception {
        for (String path : List.of("/api/b2b/v1/it-probe/mine", "/api/b2b;x/v1/it-probe/mine")) {
            assertThat(body(get(path, "Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8"))
                            .get("message")
                            .asString())
                    .isEqualTo("请先登录。");
            assertThat(body(get(path, "Accept-Language", "en-US"))
                            .get("message")
                            .asString())
                    .isEqualTo("Please sign in to continue.");
            assertThat(body(get(path)).get("message").asString()).isEqualTo("Please sign in to continue.");
        }
        for (String tag : List.of("zh", "zh-HK", "zh-TW", "zh-SG", "zh-Hans-CN")) {
            assertThat(body(get(B2B + "/it-probe/mine", "Accept-Language", tag))
                            .get("message")
                            .asString())
                    .as(tag)
                    .isEqualTo("请先登录。");
        }
        assertThat(body(get(B2B + "/it-probe/mine", "Accept-Language", "fr-FR"))
                        .get("message")
                        .asString())
                .isEqualTo("Please sign in to continue.");
        // 过滤器里的拒绝同样本地化；买家接口仍只有英文
        assertThat(body(send("GET", B2B + "/config", "Accept-Language", "zh-CN"))
                        .get("message")
                        .asString())
                .isEqualTo("未找到所请求的资源。");
        assertThat(body(send("POST", B2B + "/x", "X-Edge-Key", EDGE_A, "Origin", SITE, "Accept-Language", "zh-CN"))
                        .get("message")
                        .asString())
                .isEqualTo("会话已过期，请刷新页面后重试。");
        assertThat(body(send("GET", "/api/buyer/v1/it-probe/mine", "Accept-Language", "zh-CN"))
                        .get("message")
                        .asString())
                .isEqualTo("Please sign in to continue.");
    }

    // ---------------------------------------------------------------- 配置

    @Test
    void configIsOffByDefaultUncachedAndIssuesTheToken() throws Exception {
        HttpResponse<String> r = get(B2B + "/config");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(r.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(setCookie(r, "XSRF-TOKEN")).contains("SameSite=Lax").doesNotContain("Domain");
        assertThat(setCookie(r, "SHOP_B2B_SID")).as("读配置不建会话").isNull();
        JsonNode c = body(r);
        for (String off : List.of("inquiryEnabled", "accountEnabled", "chatEnabled", "aiEnabled", "humanOnline")) {
            assertThat(c.get(off).asBoolean()).as(off).isFalse();
        }
        assertThat(c.get("consentVersion").asString()).isEqualTo("2026-11");
        assertThat(c.get("uploadMaxBytes").asLong()).isEqualTo(10_485_760L);
        assertThat(c.get("uploadMaxFiles").asInt()).isEqualTo(5);
        assertThat(c.path("turnstileSiteKey").isNull()
                        || c.path("turnstileSiteKey").isMissingNode())
                .isTrue();

        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'b2b.inquiry'")
                .update();
        flags.invalidate();
        try {
            assertThat(body(get(B2B + "/config")).get("inquiryEnabled").asBoolean())
                    .isTrue();
        } finally {
            jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'b2b.inquiry'")
                    .update();
            flags.invalidate();
        }
    }

    /** 迁移 460：五个开关默认全关；参数初值与代码默认值一致。 */
    @Test
    void step2FlagsAndParametersAreSeeded() {
        assertThat(jdbc.sql(
                                "SELECT flag_key FROM feature_flag WHERE enabled = 0 AND flag_key IN ('b2b.inquiry','b2b.account','chat.enabled','chat.ai','chat.translate')")
                        .query(String.class)
                        .list())
                .hasSize(5);
        java.util.Map<String, String> actual = new java.util.TreeMap<>();
        jdbc.sql(
                        "SELECT config_key, config_value FROM sys_config WHERE config_key LIKE 'chat.%' OR config_key LIKE 'b2b.upload.%'"
                                + " OR config_key IN ('b2b.consent-version','b2b.first-follow-hours','b2b.retention-months','agent.ai.role-budget.b2b-chat')")
                .query((rs, n) -> actual.put(rs.getString(1), rs.getString(2)))
                .list();
        assertThat(actual)
                .containsExactlyInAnyOrderEntriesOf(java.util.Map.ofEntries(
                        java.util.Map.entry("b2b.consent-version", "2026-11"),
                        java.util.Map.entry("b2b.first-follow-hours", "4"),
                        java.util.Map.entry("b2b.retention-months", "24"),
                        java.util.Map.entry("b2b.upload.max-bytes", "10485760"),
                        java.util.Map.entry("b2b.upload.max-files", "5"),
                        java.util.Map.entry("chat.retention-days-anonymous", "90"),
                        java.util.Map.entry("chat.route.wait-seconds", "60"),
                        java.util.Map.entry("chat.route.agent-idle-seconds", "300"),
                        java.util.Map.entry("chat.agent.capacity", "5"),
                        // 步 3（V202612229481）
                        java.util.Map.entry("chat.agent.heartbeat-seconds", "90"),
                        java.util.Map.entry("chat.session.idle-minutes", "30"),
                        java.util.Map.entry("chat.session.reopen-days", "7"),
                        java.util.Map.entry("chat.route.auto-hold-minutes", "10"),
                        java.util.Map.entry("chat.contact-card.rounds", "5"),
                        java.util.Map.entry("chat.mail.pending-minutes", "10"),
                        java.util.Map.entry("chat.mail.offline-minutes", "5"),
                        java.util.Map.entry("chat.mail.offline-dedup-minutes", "30"),
                        java.util.Map.entry("chat.ai.session-turns", "40"),
                        java.util.Map.entry("chat.ai.visitor-daily", "100"),
                        java.util.Map.entry("chat.ai.ip-daily", "200"),
                        // 步 4（V202612229502）
                        java.util.Map.entry("chat.ai.quiet-millis", "800"),
                        java.util.Map.entry("chat.ai.timeout-seconds", "20"),
                        java.util.Map.entry("chat.ai.blocked-terms", ""),
                        java.util.Map.entry("chat.translate.recent", "30"),
                        java.util.Map.entry("chat.translate.timeout-seconds", "8"),
                        java.util.Map.entry("agent.ai.role-budget.b2b-chat", "50")));
    }
}
