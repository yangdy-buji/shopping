package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.application.PassportServiceClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Passport 权限目录登记（变更 5-#785，计划 Task 2）：模拟 Passport 的令牌与目录端点（JDK HttpServer）。
 *
 * <ul>
 *   <li>LOCAL 模式不调用任何 Passport 接口，启动也不需要 Passport 可达（Review Focus 4）；
 *   <li>PASSPORT 模式启动后登记目录：client_credentials + Basic 取令牌，Bearer 调目录接口，不含 system:account / system:role、
 *       不发 admin 预设；
 *   <li>目录登记失败只记 WARN，不阻止启动；
 *   <li>令牌缓存到过期前 60 秒。
 * </ul>
 *
 * 每个嵌套类一个上下文（模式与 issuer 不同）；MySQL 与 Redis 容器由全部上下文共用。各上下文的 issuer 用不同路径前缀，
 * 按前缀区分请求来自哪个上下文。
 */
class PassportCatalogIntegrationTest {

    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withDatabaseName("shop");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withCommand("redis-server", "--notify-keyspace-events", "Egx")
            .withExposedPorts(6379);
    static final HttpServer PASSPORT;
    static final List<Recorded> REQUESTS = new CopyOnWriteArrayList<>();
    static final AtomicInteger TOKENS = new AtomicInteger();
    /** 置位时下一次成员查询返回 403 insufficient_scope（模拟缓存的令牌缺新授予的 scope）。 */
    static final AtomicBoolean FORBID_NEXT_MEMBERS = new AtomicBoolean();
    /** CatalogRegistration 的 WARN 日志（由各上下文里的 {@link WarnCapture} 挂上）。 */
    static final List<String> WARNINGS = new CopyOnWriteArrayList<>();

    static final JsonMapper JSON = JsonMapper.builder().build();

    record Recorded(String method, String path, String query, String authorization, String body) {}

    static {
        MYSQL.start();
        REDIS.start();
        try {
            PASSPORT = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            PASSPORT.createContext("/", PassportCatalogIntegrationTest::handle);
            PASSPORT.start();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** /ok：正常；/down：目录接口 503；/local：LOCAL 上下文用，不应收到任何请求。 */
    static void handle(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        REQUESTS.add(new Recorded(
                ex.getRequestMethod(),
                path,
                ex.getRequestURI().getQuery(),
                ex.getRequestHeaders().getFirst("Authorization"),
                body));
        if (path.endsWith("/oauth2/token")) {
            respond(
                    ex,
                    200,
                    "{\"access_token\":\"tok-" + TOKENS.incrementAndGet()
                            + "\",\"token_type\":\"Bearer\",\"expires_in\":300,\"scope\":\"rbac.catalog rbac.read\"}");
        } else if (path.endsWith("/permission-catalog")) {
            if (path.startsWith("/down/")) {
                respond(ex, 503, "{\"error\":\"unavailable\"}");
            } else {
                respond(
                        ex,
                        200,
                        "{\"added\":1,\"updated\":0,\"deprecated\":0,\"restored\":0,\"presetRolesTouched\":[]}");
            }
        } else if (path.endsWith("/members") && FORBID_NEXT_MEMBERS.compareAndSet(true, false)) {
            respond(ex, 403, "{\"error\":\"insufficient_scope\",\"message\":\"insufficient_scope\"}");
        } else if (path.endsWith("/members")) {
            respond(
                    ex,
                    200,
                    "{\"items\":[{\"sub\":\"s-1\",\"username\":\"alice\",\"email\":\"a@x.test\",\"name\":\"A\","
                            + "\"accountEnabled\":true,\"status\":\"ACTIVE\",\"externalId\":\"12\",\"roles\":[\"cs\"],"
                            + "\"updatedAt\":\"2026-11-14T10:00:00Z\"}],\"page\":0,\"size\":100,\"total\":1}");
        } else {
            respond(ex, 404, "{\"error\":\"not_found\"}");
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
    static void stopPassport() {
        PASSPORT.stop(0);
    }

    static String base() {
        return "http://127.0.0.1:" + PASSPORT.getAddress().getPort();
    }

    static List<Recorded> requests(String prefix) {
        return REQUESTS.stream().filter(r -> r.path().startsWith(prefix + "/")).toList();
    }

    static void infra(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        // 共用容器在繁忙的共享机器上首次握手可能超过默认 3 秒
        r.add("spring.datasource.hikari.connection-timeout", () -> "30000");
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        r.add("spring.flyway.enabled", () -> "true");
        r.add("management.server.port", () -> "0");
        r.add("shop.passport.client-id", () -> "shopping-admin");
        r.add("shop.passport.client-secret", () -> "s3cret:with/odd chars");
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles({"web", "test"})
    class LocalMode {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry r) {
            infra(r);
            r.add("shop.auth.staff-mode", () -> "LOCAL");
            r.add("shop.passport.issuer", () -> base() + "/local");
        }

        @Autowired
        ApplicationContext context;

        @Test
        void localModeNeverCallsPassport() {
            assertThat(context.getBean(StaffAuthProperties.class).staffMode())
                    .isEqualTo(StaffAuthProperties.StaffMode.LOCAL);
            await().during(Duration.ofSeconds(2))
                    .atMost(Duration.ofSeconds(5))
                    .until(() -> requests("/local").isEmpty());
        }
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles({"web", "test"})
    class PassportMode {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry r) {
            infra(r);
            r.add("shop.auth.staff-mode", () -> "PASSPORT");
            r.add("shop.passport.issuer", () -> base() + "/ok");
        }

        @Autowired
        PassportProperties passport;

        @Autowired
        StaffAuthProperties auth;

        @Autowired
        JsonMapper json;

        /**
         * 启动后的目录登记在另一个线程里取令牌：先等它的 PUT 到达（令牌已取完），之后本上下文不会再有别处取令牌，
         * 各用例按 TOKENS 计数断言才是确定的（否则登记的取令牌可能夹在用例的两次读数之间）。
         */
        @BeforeEach
        void awaitStartupRegistration() {
            await().atMost(Duration.ofSeconds(20))
                    .until(() ->
                            requests("/ok").stream().anyMatch(r -> r.method().equals("PUT")));
        }

        @Test
        void passportModeRegistersCatalogWithoutDeprecatedCodes() {
            Recorded put = await().atMost(Duration.ofSeconds(20))
                    .until(
                            () -> requests("/ok").stream()
                                    .filter(r -> r.method().equals("PUT"))
                                    .findFirst()
                                    .orElse(null),
                            r -> r != null);
            assertThat(put.path()).isEqualTo("/ok/api/service/apps/shopping/permission-catalog");
            assertThat(put.authorization()).startsWith("Bearer tok-");

            Recorded token = requests("/ok").stream()
                    .filter(r -> r.path().equals("/ok/oauth2/token"))
                    .findFirst()
                    .orElseThrow();
            Map<String, String> form = form(token.body());
            assertThat(form)
                    .containsEntry("grant_type", "client_credentials")
                    .containsEntry("scope", "rbac.catalog rbac.read");
            assertThat(token.authorization()).startsWith("Basic ");
            String basic =
                    new String(Base64.getDecoder().decode(token.authorization().substring(6)), StandardCharsets.UTF_8);
            String[] idSecret = basic.split(":", 2);
            assertThat(URLDecoder.decode(idSecret[0], StandardCharsets.UTF_8)).isEqualTo("shopping-admin");
            assertThat(URLDecoder.decode(idSecret[1], StandardCharsets.UTF_8)).isEqualTo("s3cret:with/odd chars");

            JsonNode body = JSON.readTree(put.body());
            assertThat(body.path("version").asString()).isNotBlank();
            List<String> codes = StreamSupport.stream(body.path("permissions").spliterator(), false)
                    .map(p -> p.path("code").asString())
                    .toList();
            assertThat(codes)
                    .contains("cs:case", "trade:order:read")
                    .doesNotContain("system:account", "system:role", "*");
            assertThat(body.path("permissions").get(0).has("sensitive")).isTrue();
            List<String> keys = new ArrayList<>();
            for (JsonNode preset : body.path("presetRoles")) {
                keys.add(preset.path("key").asString());
                for (JsonNode code : preset.path("permissions")) {
                    assertThat(codes).contains(code.asString());
                }
            }
            assertThat(keys).contains("cs", "cs_lead", "risk").doesNotContain("admin");
            assertThat(passport.toString()).doesNotContain("s3cret");
        }

        @Test
        void tokenIsCachedUntilNearExpiry() {
            MutableClock clock = new MutableClock(Instant.parse("2026-11-14T00:00:00Z"));
            PassportServiceClient client = new PassportServiceClient(passport, auth, json, clock);
            int before = TOKENS.get();

            PassportApi.Page<PassportMember> page =
                    client.members(Instant.parse("2026-11-14T09:55:00Z"), null, null, 0, 100);
            assertThat(page.items()).singleElement().satisfies(m -> {
                assertThat(m.sub()).isEqualTo("s-1");
                assertThat(m.updatedAt()).isEqualTo(Instant.parse("2026-11-14T10:00:00Z"));
                assertThat(m.roles()).containsExactly("cs");
            });
            assertThat(TOKENS.get()).isEqualTo(before + 1);
            Recorded members = requests("/ok").stream()
                    .filter(r -> r.path().endsWith("/members"))
                    .reduce((a, b) -> b)
                    .orElseThrow();
            assertThat(members.query())
                    .contains("updatedSince=2026-11-14T09:55:00Z")
                    .contains("page=0")
                    .contains("size=100")
                    .doesNotContain("permission=");
            assertThat(members.authorization()).isEqualTo("Bearer tok-" + TOKENS.get());

            // expires_in = 300：240 秒内复用
            clock.advance(Duration.ofSeconds(239));
            client.members(null, "system:audit", "ACTIVE", 1, 50);
            assertThat(TOKENS.get()).isEqualTo(before + 1);

            // 过期前 60 秒起重新取
            clock.advance(Duration.ofSeconds(2));
            client.members(null, null, null, 0, 10);
            assertThat(TOKENS.get()).isEqualTo(before + 2);
        }

        @Test
        void insufficientScopeDropsCachedTokenAndRetriesOnce() {
            PassportServiceClient client = new PassportServiceClient(
                    passport, auth, json, new MutableClock(Instant.parse("2026-11-14T00:00:00Z")));
            client.members(null, null, null, 0, 10);
            int before = TOKENS.get();
            FORBID_NEXT_MEMBERS.set(true);

            assertThat(client.members(null, null, null, 0, 10).items()).hasSize(1);
            assertThat(TOKENS.get()).isEqualTo(before + 1);
            List<Recorded> calls = requests("/ok").stream()
                    .filter(r -> r.path().endsWith("/members"))
                    .toList();
            assertThat(calls.get(calls.size() - 2).authorization()).isEqualTo("Bearer tok-" + before);
            assertThat(calls.get(calls.size() - 1).authorization()).isEqualTo("Bearer tok-" + (before + 1));
        }
    }

    /** 把 CatalogRegistration 的 WARN 记到 {@link #WARNINGS}：在上下文内挂上，晚于 Spring Boot 对 Logback 的初始化。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class WarnCapture {
        @Bean
        AppenderBase<ILoggingEvent> catalogWarnCapture() {
            AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
                @Override
                protected void append(ILoggingEvent e) {
                    if (e.getLevel() == Level.WARN) {
                        WARNINGS.add(e.getFormattedMessage());
                    }
                }
            };
            appender.start();
            ((Logger) LoggerFactory.getLogger("com.yuanyuan.user.application.CatalogRegistration"))
                    .addAppender(appender);
            return appender;
        }
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles({"web", "test"})
    @Import(WarnCapture.class)
    class PassportDown {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry r) {
            infra(r);
            r.add("shop.auth.staff-mode", () -> "PASSPORT");
            r.add("shop.passport.issuer", () -> base() + "/down");
        }

        @Autowired
        ApplicationContext context;

        @Test
        void catalogFailureDoesNotBlockStartup() {
            await().atMost(Duration.ofSeconds(20))
                    .until(() ->
                            requests("/down").stream().anyMatch(r -> r.method().equals("PUT")));
            await().atMost(Duration.ofSeconds(10))
                    .until(() -> WARNINGS.stream()
                            .anyMatch(w -> w.contains("catalog registration failed") && w.contains("status=503")));
            assertThat(context.getBean(PassportApi.class)).isNotNull();
            assertThat(WARNINGS).noneMatch(w -> w.contains("s3cret") || w.contains("tok-"));
        }
    }

    /** issuer 不可达（连接被拒）：同样只记 WARN（status=0 unavailable），应用照常启动。 */
    @Nested
    @SpringBootTest
    @ActiveProfiles({"web", "test"})
    @Import(WarnCapture.class)
    class PassportUnreachable {

        @DynamicPropertySource
        static void props(DynamicPropertyRegistry r) {
            infra(r);
            r.add("shop.auth.staff-mode", () -> "PASSPORT");
            r.add("shop.passport.issuer", () -> "http://127.0.0.1:1/unreachable");
        }

        @Autowired
        ApplicationContext context;

        @Test
        void unreachablePassportDoesNotBlockStartup() {
            await().atMost(Duration.ofSeconds(20))
                    .until(() -> WARNINGS.stream()
                            .anyMatch(w -> w.contains("catalog registration failed")
                                    && w.contains("status=0")
                                    && w.contains("error=unavailable")));
            assertThat(context.getBean(PassportApi.class)).isNotNull();
        }
    }

    static Map<String, String> form(String body) {
        Map<String, String> out = new java.util.HashMap<>();
        for (String pair : body.split("&")) {
            String[] kv = pair.split("=", 2);
            out.put(
                    URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                    kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
        return out;
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
