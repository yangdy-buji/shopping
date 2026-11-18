package com.yuanyuan.spi.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.open.api.ChannelOpenError;
import com.yuanyuan.channel.open.api.SupportToolApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.config.api.SpiPackageStateApi;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.spi.runtime.plugin.SpiPackageStates;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 客服工具迁成接入包后的整条链路（平台 SPI 计划 M2 验收）：MySQL + Redis，接入包 {@code support-stub} 从正式产物 zip 解压的包目录
 * （{@code target/payment-plugins}）加载，经运行时调用；HTTP 打真实的 web-hook 控制器。
 *
 * <ul>
 *   <li>包从 zip 加载、ACTIVE、非关键，提供方 {@code stub}
 *   <li>新路径 {@code /webhooks/support/{code}/{connectionId}} 与旧路径 {@code /webhooks/support/{provider}} 都可用：同一个签名请求先到的一条
 *       PUBLISHED、另一条 DUPLICATE（收件箱只一行，provider 仍是大写 STUB）；新路径的 code 不区分大小写
 *   <li>错签名在两条路径上都是 400；连接不存在、连接属于别的提供方按验签失败 400；不认识的工具 400；载荷不合规、字段过长 400
 *   <li>出站经包：取会话为空、回写字段与删除会话不访问外部，调用记录记 STUBBED；侧栏验签经包，provider 为 STUB
 *   <li>后台停用包（R6）后 webhook 回 503（外部工具会重投）、出站调用记 FAILED；重新启用后恢复
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SupportToolIntegrationTest {

    /** application-test.yml 的 {@code shop.channel.support.stub.secret}（连接 support-stub 读同一属性）。 */
    static final String SECRET = "support_test_local_only";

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

    @Autowired
    SupportToolApi tools;

    @Autowired
    SpiInvoker spi;

    @Autowired
    SpiPackageStateApi packageStates;

    @Autowired
    SpiPackageStates runtimeStates;

    @Autowired
    MeterRegistry meters;

    @Autowired
    JdbcClient jdbc;

    @Test
    @Order(1)
    void packageIsLoadedFromItsZip() {
        assertThat(spi.packages())
                .filteredOn(p -> p.code().equals("support-stub"))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                    assertThat(p.critical()).isFalse();
                    assertThat(p.providers()).anySatisfy(x -> assertThat(x).contains("stub"));
                });
    }

    @Test
    @Order(2)
    void newAndLegacyPathsBothAcceptedAndShareTheInbox() throws Exception {
        String first = created("evt-m2-a-" + UUID.randomUUID());
        HttpResponse<String> legacy = post("/webhooks/support/stub", first, now(), null);
        assertThat(legacy.statusCode()).as(legacy.body()).isEqualTo(200);
        assertThat(legacy.body()).contains("PUBLISHED");
        assertThat(post("/webhooks/support/stub/support-stub", first, now(), null)
                        .body())
                .contains("DUPLICATE");

        String second = created("evt-m2-b-" + UUID.randomUUID());
        HttpResponse<String> fresh = post("/webhooks/support/stub/support-stub", second, now(), null);
        assertThat(fresh.statusCode()).as(fresh.body()).isEqualTo(200);
        assertThat(fresh.body()).contains("PUBLISHED");
        assertThat(post("/webhooks/support/stub", second, now(), null).body()).contains("DUPLICATE");
        // 新路径的 code 不区分大小写
        assertThat(post("/webhooks/support/STUB/support-stub", second, now(), null)
                        .body())
                .contains("DUPLICATE");

        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM open_webhook_inbox WHERE provider = 'STUB' AND channel_event_id IN (?, ?)")
                        .param(eventId(first))
                        .param(eventId(second))
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    @Order(3)
    void badRequestsAre400OnBothPaths() throws Exception {
        String body = created("evt-m2-bad-" + UUID.randomUUID());
        for (String path : new String[] {"/webhooks/support/stub", "/webhooks/support/stub/support-stub"}) {
            assertSignatureInvalid(post(path, body, now(), "deadbeef"));
            assertSignatureInvalid(post(path, body, null, null));
            assertSignatureInvalid(post(path, body, now() - 3600, null));
            assertSignatureInvalid(post(path, "not json", now(), null));
            assertSignatureInvalid(post(
                    path,
                    "{\"id\":\"evt-long\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"" + "x".repeat(65) + "\"}}",
                    now(),
                    null));
        }
        // 连接不存在、连接属于别的提供方：按验签失败，不暴露连接是否存在
        assertSignatureInvalid(post("/webhooks/support/stub/no-such-connection", body, now(), null));
        assertSignatureInvalid(post("/webhooks/support/stub/stripe-vsmall", body, now(), null));
        // 不认识的工具
        HttpResponse<String> unknown = post("/webhooks/support/unknown/support-stub", body, now(), null);
        assertThat(unknown.statusCode()).isEqualTo(400);
        assertThat(unknown.body()).contains(ChannelOpenError.CHANNEL_OPEN_PROVIDER_UNKNOWN.code());
        assertThat(jdbc.sql("SELECT COUNT(*) FROM open_webhook_inbox WHERE channel_event_id = ?")
                        .param(eventId(body))
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    @Order(4)
    void outboundCallsAndSidebarGoThroughThePackage() {
        double before = packageCalls();
        String ticket = "T-M2-" + UUID.randomUUID();
        assertThat(tools.fetchTicket("stub", ticket)).isNull();
        tools.updateTicketFields("stub", ticket, Map.of("caseNo", "CS-M2-1"));
        tools.deleteConversation("STUB", ticket);
        assertThat(jdbc.sql(
                                "SELECT operation, result FROM support_tool_call_log WHERE provider = 'STUB' AND ticket_id = ?"
                                        + " ORDER BY operation")
                        .param(ticket)
                        .query((rs, i) -> rs.getString(1) + ":" + rs.getString(2))
                        .list())
                .containsExactly("DELETE_CONVERSATION:STUBBED", "FETCH_TICKET:STUBBED", "UPDATE_FIELDS:STUBBED");

        String sidebar = "{\"ticket_id\":\"" + ticket + "\",\"customer_email\":\"m2@example.test\"}";
        SupportToolApi.SidebarRequest r = tools.verifySidebarRequest(
                "stub", signedHeaders(sidebar, now()), sidebar.getBytes(StandardCharsets.UTF_8));
        assertThat(r.provider()).isEqualTo("STUB");
        assertThat(r.ticketId()).isEqualTo(ticket);
        assertThatThrownBy(() -> tools.verifySidebarRequest(
                        "stub",
                        Map.of("x-support-timestamp", String.valueOf(now()), "x-support-signature", "deadbeef"),
                        sidebar.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID.code()));
        assertThat(packageCalls())
                .as("calls went through the runtime to the package")
                .isGreaterThan(before);
    }

    @Test
    @Order(5)
    void disabledPackageAnswers503UntilEnabledAgain() throws Exception {
        String body = created("evt-m2-off-" + UUID.randomUUID());
        String ticket = "T-M2-OFF-" + UUID.randomUUID();
        packageStates.setDisabled("support-stub", true, 1L);
        runtimeStates.reconcile();
        try {
            HttpResponse<String> off = post("/webhooks/support/stub/support-stub", body, now(), null);
            assertThat(off.statusCode()).as(off.body()).isEqualTo(503);
            assertThat(off.body()).contains(ChannelOpenError.CHANNEL_OPEN_UNAVAILABLE.code());
            assertThat(post("/webhooks/support/stub", body, now(), null).statusCode())
                    .isEqualTo(503);
            assertThatThrownBy(() -> tools.updateTicketFields("stub", ticket, Map.of("caseNo", "CS-M2-2")))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.code()).isEqualTo(ChannelOpenError.CHANNEL_OPEN_UNAVAILABLE.code()));
            assertThat(jdbc.sql("SELECT result FROM support_tool_call_log WHERE ticket_id = ?")
                            .param(ticket)
                            .query(String.class)
                            .list())
                    .containsExactly("FAILED");
        } finally {
            packageStates.setDisabled("support-stub", false, 1L);
            runtimeStates.reconcile();
        }
        // 外部工具重投：重新启用后同一事件被收下
        assertThat(post("/webhooks/support/stub/support-stub", body, now(), null)
                        .body())
                .contains("PUBLISHED");
    }

    // ---------------------------------------------------------------- 工具

    private double packageCalls() {
        return meters.find("shop.spi.calls").tag("plugin", "support-stub").counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }

    private static String created(String eventId) {
        return "{\"id\":\"" + eventId + "\",\"type\":\"ticket.created\",\"created_at\":\"2026-12-10T10:00:00Z\","
                + "\"ticket\":{\"id\":\"T-" + eventId + "\"}}";
    }

    private static String eventId(String body) {
        int i = body.indexOf("\"id\":\"") + 6;
        return body.substring(i, body.indexOf('"', i));
    }

    private static void assertSignatureInvalid(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(400);
        assertThat(r.body()).contains(ChannelOpenError.CHANNEL_OPEN_SIGNATURE_INVALID.code());
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    private static Map<String, String> signedHeaders(String body, long ts) {
        return Map.of(
                "x-support-timestamp",
                String.valueOf(ts),
                "x-support-signature",
                Hashes.hmacSha256Hex(SECRET.getBytes(StandardCharsets.UTF_8), ts + "." + body));
    }

    /** ts 为空时不带签名头；sig 为空时用测试密钥签名。 */
    private HttpResponse<String> post(String path, String body, Long ts, String sig) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (ts != null) {
            String s =
                    sig != null ? sig : Hashes.hmacSha256Hex(SECRET.getBytes(StandardCharsets.UTF_8), ts + "." + body);
            b.header("X-Support-Timestamp", String.valueOf(ts)).header("X-Support-Signature", s);
        }
        return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
