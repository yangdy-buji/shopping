package com.yuanyuan.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.bmf.plugin.BusinessPlugin;
import com.yuanyuan.bmf.spec.BizExt;
import com.yuanyuan.bmf.spec.BizInstance;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.SpiPackageStates;
import com.yuanyuan.spi.testkit.EchoProvider;
import com.yuanyuan.spi.testkit.GreetingExt;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 管理后台「平台配置 → 扩展与接入」（平台 SPI 计划 R6 验收，变更 platform-spi #270–#279）：真实 HTTP + 权限 + 审计，应用带着测试包启动。
 *
 * <ul>
 *   <li>包列表列出测试包与模板包（含加载失败的 test-broken）；
 *   <li>停用一个包后，它的调用立即改走父身份的绑定（提供方）或父身份、平台默认实现（业务扩展）；重新启用后回到原来的实现；
 *       状态写进 sys_config 停用清单（重启后由 {@link SpiPackageStates} 在启动时对齐，见 SpiInvokerTest#packageStatesFollowTheDisabledListInSysConfig）；
 *   <li>业务身份树、合并后的配置逐项标出来源；新增与停用身份，停用后不能再产生新订单；
 *   <li>没有权限的账号 403；每次变更记审计。
 * </ul>
 * 绑定：根 {@code 2c} 绑 alpha、{@code vsmall.2c} 绑 beta；alpha 另在 {@code vsmall.2c} 有问候扩展，平台默认包在所有身份上兜底。
 * 停用包会影响同一上下文的其他用例，所以单独一个上下文、跑完即关（不与 SpiRuntimeIsolationIntegrationTest 共用）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.biz.identities[2c].capabilities.test-echo.providers[0]=alpha",
            "shop.biz.identities[2c].settings.locale=en-US",
            "shop.biz.identities[vsmall.2c].capabilities.test-echo.providers[0]=beta",
            "shop.biz.identities[self.vsmall.2c].settings.locale=en-GB",
            // 后台对齐由接口提交后直接触发；定时对齐放慢，免得与用例交错
            "shop.spi.state-sync-interval=1h",
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SpiAdminHttpIntegrationTest {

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

        /** 平台默认包：未声明身份、对所有身份成立（bmf 缺省按声明的身份匹配，须覆盖 isSupport）。 */
        @Bean
        BusinessPlugin platformDefaultGreeting() {
            BusinessPlugin plugin = new BusinessPlugin() {
                @Override
                public boolean isSupport(BizInstance bizInstance) {
                    return true;
                }
            };
            plugin.withSolution("platform-default-greeting", 100, DefaultGreeting.class);
            plugin.setName("platform-default-greeting");
            return plugin;
        }
    }

    public static class DefaultGreeting extends BizExt implements GreetingExt {
        @Override
        public String greet(String name) {
            return "default greets " + name;
        }
    }

    @DynamicPropertySource
    static void plugins(DynamicPropertyRegistry registry) {
        registry.add("shop.spi.plugins-dir", SpiRuntimeIsolationIntegrationTest::pluginsDir);
    }

    static final String SPI = "/api/admin/v1/spi";
    /** 预置角色：运维（spi:read、spi:manage，没有 biz-identity:manage）、客服（都没有）。 */
    static final String ROLE_OPS = "8";

    static final String ROLE_CS = "4";
    static final String CHILD = "dropship.self.vsmall.2c";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    SpiInvoker spi;

    @Autowired
    BizIdentityApi bizIdentities;

    Browser admin;
    Browser ops;
    Browser cs;

    @BeforeAll
    void login() throws Exception {
        admin = new Browser();
        enroll(admin, "admin@example.test", "Test-Admin-Password-1");
        ops = signIn(created(ROLE_OPS, "ops"));
        cs = signIn(created(ROLE_CS, "cs"));
    }

    private String echoProvider() {
        return spi.provider(EchoProvider.class, BizContext.of(CHILD))
                .execute((p, c) -> p.echo(c, "x"))
                .providerCode();
    }

    private String greet() {
        return spi.ext(GreetingExt.class, BizContext.of(CHILD))
                .first(e -> e.greet("ann"))
                .orElse("none");
    }

    private JsonNode pkg(String code) throws Exception {
        for (JsonNode n : body(ops.get(SPI + "/packages"))) {
            if (n.get("code").asString().equals(code)) {
                return n;
            }
        }
        throw new AssertionError("package " + code + " not listed");
    }

    @Test
    @Order(1)
    void listsTheTestPackagesAndTheTemplateWithTheirStatus() throws Exception {
        JsonNode list = body(ops.get(SPI + "/packages"));
        List<String> codes = new java.util.ArrayList<>();
        list.forEach(n -> codes.add(n.get("code").asString()));
        assertThat(codes).contains("test-alpha", "test-beta", "test-slow", "test-broken", "template");
        // 平台默认包（R3，挂根身份 2c）列在最前、固定启用、不能停用
        assertThat(codes.getFirst()).isEqualTo("platform");
        assertThat(pkg("platform").get("type").asString()).isEqualTo("platform");
        assertThat(pkg("platform").get("state").asString()).isEqualTo("ACTIVE");
        assertError(ops.send("POST", SPI + "/packages/platform/disable", "{}"), 409, "COMMON_CONFLICT");

        JsonNode template = pkg("template");
        assertThat(template.get("state").asString()).isEqualTo("ACTIVE");
        assertThat(template.get("type").asString()).isEqualTo("connector");
        assertThat(template.get("critical").asBoolean()).isFalse();
        assertThat(template.get("disabledInConfig").asBoolean()).isFalse();
        JsonNode broken = pkg("test-broken");
        assertThat(broken.get("state").asString()).isEqualTo("FAILED");
        assertThat(broken.get("error").asString()).contains("broken plugin cannot initialize");

        echoProvider();
        JsonNode beta = pkg("test-beta");
        assertThat(beta.get("calls1h").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(beta.get("failureRate1h").asDouble()).isZero();
    }

    @Test
    @Order(2)
    void accountsWithoutThePermissionsGet403() throws Exception {
        assertThat(cs.get(SPI + "/packages").statusCode()).isEqualTo(403);
        assertThat(cs.get(SPI + "/biz-identities").statusCode()).isEqualTo(403);
        assertThat(cs.get(SPI + "/biz-identities/" + CHILD + "/config").statusCode())
                .isEqualTo(403);
        assertThat(cs.get("/api/admin/v1/system/biz-identities").statusCode()).isEqualTo(403);
        assertThat(cs.send("POST", SPI + "/packages/template/disable", "{}").statusCode())
                .isEqualTo(403);
        // 运维能启停包，不能维护业务身份
        assertThat(ops.get("/api/admin/v1/system/biz-identities").statusCode()).isEqualTo(200);
        assertThat(ops.send("POST", SPI + "/biz-identities", "{\"code\":\"s7.vsmall.2c\",\"name\":\"x\"}")
                        .statusCode())
                .isEqualTo(403);
        assertThat(audits("spi:package:disable")).isZero();
    }

    @Test
    @Order(3)
    void disablingAPackageRoutesItsCallsToTheParentIdentityOrTheDefaultUntilItIsEnabledAgain() throws Exception {
        assertThat(echoProvider()).isEqualTo("beta");
        assertThat(greet()).isEqualTo("alpha greets ann");

        // 停用 beta（vsmall.2c 上的绑定）：提供方改走根身份上绑定的 alpha
        JsonNode beta = body(ops.send("POST", SPI + "/packages/test-beta/disable", "{\"reason\":\"incident\"}"));
        assertThat(beta.get("state").asString()).isEqualTo("DISABLED");
        assertThat(beta.get("disabledInConfig").asBoolean()).isTrue();
        assertThat(echoProvider()).isEqualTo("alpha");
        assertThatThrownBy(() -> spi.provider(EchoProvider.class, BizContext.of(CHILD))
                        .byCode("beta")
                        .call((p, c) -> p.echo(c, "x")))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.UNSUPPORTED));

        // 停用 alpha：业务扩展沿身份链落到平台默认包
        assertOk(ops.send("POST", SPI + "/packages/test-alpha/disable", "{}"));
        assertThat(greet()).isEqualTo("default greets ann");
        assertThat(sysConfig()).isEqualTo("test-alpha,test-beta");
        assertThat(audits("spi:package:disable")).isEqualTo(2);
        // 重复停用不改清单、不再记审计
        assertOk(ops.send("POST", SPI + "/packages/test-alpha/disable", "{}"));
        assertThat(audits("spi:package:disable")).isEqualTo(2);

        // 本实例与清单一致：定时对齐不会改变任何状态
        assertThat(states.reconcile()).isEmpty();

        // 重新启用：回到原来的实现
        JsonNode alpha = body(ops.send("POST", SPI + "/packages/test-alpha/enable", "{}"));
        assertThat(alpha.get("state").asString()).isEqualTo("ACTIVE");
        assertThat(greet()).isEqualTo("alpha greets ann");
        assertThat(echoProvider()).isEqualTo("alpha");
        assertOk(ops.send("POST", SPI + "/packages/test-beta/enable", "{}"));
        assertThat(echoProvider()).isEqualTo("beta");
        assertThat(sysConfig()).isEmpty();
        assertThat(audits("spi:package:enable")).isEqualTo(2);

        // 加载失败的包不能在后台启停；未加载的包 404
        assertError(ops.send("POST", SPI + "/packages/test-broken/enable", "{}"), 409, "COMMON_CONFLICT");
        assertError(ops.send("POST", SPI + "/packages/nope/disable", "{}"), 404, "COMMON_NOT_FOUND");
        // 参数页不列出、也不能改这个键
        assertThat(body(admin.get("/api/admin/v1/system/configs")).toString())
                .doesNotContain(SpiPackageStates.CONFIG_KEY);
        assertError(
                admin.send(
                        "PUT",
                        "/api/admin/v1/system/configs/" + SpiPackageStates.CONFIG_KEY,
                        "{\"value\":\"template\",\"version\":0}"),
                404,
                "CONFIG_KEY_NOT_FOUND");
    }

    @Autowired
    SpiPackageStates states;

    @Test
    @Order(4)
    void identityTreeAndMergedConfigShowWhereEachEntryComesFrom() throws Exception {
        JsonNode list = body(ops.get(SPI + "/biz-identities"));
        List<String> codes = new java.util.ArrayList<>();
        list.forEach(n -> codes.add(n.get("code").asString()));
        assertThat(codes).startsWith("2c", "vsmall.2c", "self.vsmall.2c").contains(CHILD);
        assertThat(list.get(0).get("configured").asBoolean()).isTrue();

        JsonNode config = body(ops.get(SPI + "/biz-identities/" + CHILD + "/config"));
        assertThat(config.get("chain").toString())
                .isEqualTo("[\"" + CHILD + "\",\"self.vsmall.2c\",\"vsmall.2c\",\"2c\"]");
        Map<String, JsonNode> byPath = new java.util.LinkedHashMap<>();
        config.get("entries").forEach(e -> byPath.put(e.get("path").asString(), e));
        assertThat(byPath.get("capabilities.test-echo.providers").get("value").asString())
                .isEqualTo("beta");
        assertThat(byPath.get("capabilities.test-echo.providers").get("from").asString())
                .isEqualTo("vsmall.2c");
        assertThat(byPath.get("capabilities.test-echo.providers")
                        .get("inherited")
                        .asBoolean())
                .isTrue();
        assertThat(byPath.get("settings.locale").get("value").asString()).isEqualTo("en-GB");
        assertThat(byPath.get("settings.locale").get("from").asString()).isEqualTo("self.vsmall.2c");
        assertError(ops.get(SPI + "/biz-identities/s404.vsmall.2c/config"), 404, "CONFIG_BIZ_IDENTITY_NOT_FOUND");
    }

    @Test
    @Order(5)
    void identitiesCanBeAddedAndDisabledAndADisabledIdentityTakesNoNewOrders() throws Exception {
        JsonNode created = body(admin.send(
                "POST",
                SPI + "/biz-identities",
                "{\"code\":\"s2048.vsmall.2c\",\"name\":\"商家 2048\",\"reason\":\"onboarding\"}"));
        assertThat(created.get("parentCode").asString()).isEqualTo("vsmall.2c");
        assertThat(created.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(bizIdentities.exists("s2048.vsmall.2c")).isTrue();
        assertThat(bizIdentities.resolve(2048, FulfillmentType.PHYSICAL, null).code())
                .isEqualTo("s2048.vsmall.2c");
        assertError(
                admin.send("POST", SPI + "/biz-identities", "{\"code\":\"s2048.vsmall.2c\",\"name\":\"x\"}"),
                409,
                "CONFIG_BIZ_IDENTITY_EXISTS");
        assertError(
                admin.send("POST", SPI + "/biz-identities", "{\"code\":\"x.s9.vsmall.2c\",\"name\":\"x\"}"),
                409,
                "CONFIG_BIZ_IDENTITY_ILLEGAL_STATE");
        assertError(
                admin.send("POST", SPI + "/biz-identities", "{\"code\":\"Bad Code\",\"name\":\"x\"}"),
                400,
                "CONFIG_BIZ_IDENTITY_INVALID");
        assertThat(audits("biz-identity:create")).isEqualTo(1);

        // 还有启用中的子身份时不能停用
        int selfVersion = version("self.vsmall.2c");
        assertError(
                admin.send("POST", SPI + "/biz-identities/self.vsmall.2c/disable", "{\"version\":" + selfVersion + "}"),
                409,
                "CONFIG_BIZ_IDENTITY_ILLEGAL_STATE");

        // 停用服务券身份：新的服务券订单被拒（不越级回落到自营），版本过期 409
        int v = version("voucher.self.vsmall.2c");
        assertError(
                admin.send(
                        "POST",
                        SPI + "/biz-identities/voucher.self.vsmall.2c/disable",
                        "{\"version\":" + (v + 5) + "}"),
                409,
                "CONFIG_VERSION_CONFLICT");
        JsonNode disabled = body(admin.send(
                "POST",
                SPI + "/biz-identities/voucher.self.vsmall.2c/disable",
                "{\"version\":" + v + ",\"reason\":\"pause vouchers\"}"));
        assertThat(disabled.get("status").asString()).isEqualTo("DISABLED");
        assertThatThrownBy(() -> bizIdentities.resolve(1, FulfillmentType.VOUCHER, null))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_DISABLED));
        assertThat(bizIdentities.resolve(1, FulfillmentType.PHYSICAL, null).code())
                .isEqualTo("self.vsmall.2c");

        assertOk(admin.send(
                "POST",
                SPI + "/biz-identities/voucher.self.vsmall.2c/enable",
                "{\"version\":" + disabled.get("version").asInt() + "}"));
        assertThat(bizIdentities.resolve(1, FulfillmentType.VOUCHER, null).code())
                .isEqualTo("voucher.self.vsmall.2c");
        assertThat(audits("biz-identity:disable")).isEqualTo(1);
        assertThat(audits("biz-identity:enable")).isEqualTo(1);
    }

    // ---- 辅助 ----

    int version(String code) throws Exception {
        for (JsonNode n : body(admin.get(SPI + "/biz-identities"))) {
            if (n.get("code").asString().equals(code)) {
                return n.get("version").asInt();
            }
        }
        throw new AssertionError(code);
    }

    String sysConfig() {
        return jdbc.sql("SELECT config_value FROM sys_config WHERE config_key = ?")
                .param(SpiPackageStates.CONFIG_KEY)
                .query(String.class)
                .single();
    }

    long audits(String action) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ?")
                .param(action)
                .query(Long.class)
                .single();
    }

    /** 与服务端一致的 TOTP（同 AccountFlowIntegrationTest#totp）。 */
    static String totp(String secret) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.yuanyuan.user.domain.Totp").getMethod("code", String.class, long.class);
        return (String) m.invoke(null, secret, java.time.Instant.now().getEpochSecond() / 30);
    }

    void enroll(Browser b, String email, String password) throws Exception {
        JsonNode first = body(b.send(
                "POST",
                "/api/admin/v1/auth/login",
                json.writeValueAsString(Map.of("email", email, "password", password))));
        assertOk(b.send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + totp(first.get("totpSecret").asString()) + "\"}"));
    }

    JsonNode created(String role, String name) throws Exception {
        String email = name + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        JsonNode r = body(admin.send(
                "POST",
                "/api/admin/v1/system/accounts",
                json.writeValueAsString(Map.of("loginEmail", email, "name", name, "roleIds", List.of(role)))));
        ((tools.jackson.databind.node.ObjectNode) r).put("loginEmail", email);
        return r;
    }

    Browser signIn(JsonNode created) throws Exception {
        Browser b = new Browser();
        String initial = created.get("initialPassword").asString();
        enroll(b, created.get("loginEmail").asString(), initial);
        if (body(b.get("/api/admin/v1/session")).path("mustChangePassword").asBoolean()) {
            assertOk(b.send(
                    "POST",
                    "/api/admin/v1/auth/password",
                    json.writeValueAsString(
                            Map.of("currentPassword", initial, "newPassword", "Staff-" + UUID.randomUUID()))));
        }
        return b;
    }

    JsonNode body(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
        return json.readTree(r.body());
    }

    void assertOk(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
    }

    void assertError(HttpResponse<String> r, int status, String code) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
        assertThat(r.body()).contains(code);
    }

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .method(method, HttpRequest.BodyPublishers.ofString(body))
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
