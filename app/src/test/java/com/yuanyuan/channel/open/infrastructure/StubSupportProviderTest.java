package com.yuanyuan.channel.open.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.open.api.SupportToolApi;
import com.yuanyuan.channel.open.application.SupportSpiAdapter;
import com.yuanyuan.channel.open.domain.SharedSecretSigner;
import com.yuanyuan.channel.open.domain.SupportProvider;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

/**
 * 通用桩：共享密钥 HMAC + 时间窗验签，通用 JSON 标准化，toString 不泄露邮箱。
 *
 * <p>平台 SPI 计划 M2：由 channel-open 搬到 app（同包名），用例名与断言不变，只改被测对象的构造——旧的进程内 {@code StubSupportProvider} 已移出平台，
 * {@code STUB} / {@code unset} 换成下面同名同方法的测试替身：真实运行时 + 从正式产物 zip 解压的接入包 {@code support-stub}（{@code target/payment-plugins}）
 * + 平台适配器 {@link SupportSpiAdapter}（验签失败翻译回 CHANNEL_OPEN_SIGNATURE_INVALID），时钟固定在 {@code NOW}；{@code sign} 用平台保留的
 * {@link SharedSecretSigner}（同一协议，空密钥同样抛 CHANNEL_OPEN_SIGNATURE_INVALID）。所以放在 app：只有 app 同时有运行时与包目录。
 */
class StubSupportProviderTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    static final StubSupportProvider STUB = new StubSupportProvider("s3cret", 300, CLOCK);

    static Map<String, String> signed(String body, long ts) {
        return Map.of(
                SharedSecretSigner.TIMESTAMP_HEADER, String.valueOf(ts),
                SharedSecretSigner.SIGNATURE_HEADER,
                        STUB.sign(String.valueOf(ts), body.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void parsesTicketCreatedAndMessage() {
        String body = "{\"id\":\"e1\",\"type\":\"message.created\",\"created_at\":\"2026-12-10T17:59:00Z\","
                + "\"ticket\":{\"id\":\"T1\",\"customer_email\":\"a@b.test\",\"buyer_token\":\"tok\",\"order_no\":\"S1\"},"
                + "\"message\":{\"id\":\"m1\",\"from_agent\":true}}";
        SupportProvider.ParsedTicketWebhook w =
                STUB.parseWebhook(signed(body, NOW.getEpochSecond()), body.getBytes(StandardCharsets.UTF_8));
        assertThat(w.eventType()).isEqualTo("MESSAGE_CREATED");
        assertThat(w.ticketId()).isEqualTo("T1");
        assertThat(w.messageId()).isEqualTo("m1");
        assertThat(w.fromAgent()).isTrue();
        assertThat(w.buyerToken()).isEqualTo("tok");
        assertThat(w.orderNo()).isEqualTo("S1");
        assertThat(w.occurredAt()).isEqualTo(Instant.parse("2026-12-10T17:59:00Z"));
        assertThat(w.toString()).doesNotContain("a@b.test");
        assertThat(STUB.code()).isEqualTo("STUB");

        String closed = "{\"id\":\"e2\",\"type\":\"ticket.closed\",\"created_at\":\"bad\",\"ticket\":{\"id\":\"T1\"}}";
        assertThat(STUB.parseWebhook(signed(closed, NOW.getEpochSecond()), closed.getBytes(StandardCharsets.UTF_8)))
                .satisfies(x -> {
                    assertThat(x.eventType()).isEqualTo("TICKET_CLOSED");
                    assertThat(x.occurredAt()).isEqualTo(NOW);
                });
        String other = "{\"id\":\"e3\",\"type\":\"ticket.tagged\",\"ticket\":{\"id\":\"T1\"}}";
        assertThat(STUB.parseWebhook(signed(other, NOW.getEpochSecond()), other.getBytes(StandardCharsets.UTF_8))
                        .eventType())
                .isNull();
        String created = "{\"id\":\"e4\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"T2\"}}";
        assertThat(STUB.parseWebhook(signed(created, NOW.getEpochSecond()), created.getBytes(StandardCharsets.UTF_8))
                        .eventType())
                .isEqualTo("TICKET_CREATED");
    }

    @Test
    void rejectsBadSignatureStaleTimestampAndMalformedPayload() {
        String body = "{\"id\":\"e1\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"T1\"}}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        invalid(() -> STUB.parseWebhook(Map.of(), bytes));
        invalid(() -> STUB.parseWebhook(signed(body, NOW.getEpochSecond() - 301), bytes));
        invalid(() -> STUB.parseWebhook(signed(body, NOW.getEpochSecond() + 301), bytes));
        invalid(() -> STUB.parseWebhook(
                Map.of(SharedSecretSigner.TIMESTAMP_HEADER, "abc", SharedSecretSigner.SIGNATURE_HEADER, "x"), bytes));
        invalid(() -> STUB.parseWebhook(signed(body, NOW.getEpochSecond()), "{\"id\":\"tampered\"}".getBytes()));
        String noType = "{\"id\":\"e1\"}";
        invalid(() -> STUB.parseWebhook(signed(noType, NOW.getEpochSecond()), noType.getBytes(StandardCharsets.UTF_8)));
        String junk = "not json";
        invalid(() -> STUB.parseWebhook(signed(junk, NOW.getEpochSecond()), junk.getBytes(StandardCharsets.UTF_8)));
        String longTicket =
                "{\"id\":\"e1\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"" + "x".repeat(65) + "\"}}";
        invalid(() -> STUB.parseWebhook(
                signed(longTicket, NOW.getEpochSecond()), longTicket.getBytes(StandardCharsets.UTF_8)));
        String longSidebar = "{\"ticket_id\":\"" + "y".repeat(65) + "\"}";
        invalid(() -> STUB.verifySidebar(
                signed(longSidebar, NOW.getEpochSecond()), longSidebar.getBytes(StandardCharsets.UTF_8)));
        // 未配置密钥：一律拒绝
        StubSupportProvider unset = new StubSupportProvider("", 300, CLOCK);
        invalid(() -> unset.parseWebhook(signed(body, NOW.getEpochSecond()), bytes));
        invalid(() -> unset.sign("1", bytes));
    }

    @Test
    void verifiesSidebarAndStubsOutboundCalls() {
        String body =
                "{\"ticket_id\":\"T9\",\"customer_email\":\"c@d.test\",\"buyer_token\":\"tok\",\"order_no\":null}";
        SupportToolApi.SidebarRequest r =
                STUB.verifySidebar(signed(body, NOW.getEpochSecond()), body.getBytes(StandardCharsets.UTF_8));
        assertThat(r.ticketId()).isEqualTo("T9");
        assertThat(r.orderNo()).isNull();
        assertThat(r.provider()).isEqualTo("STUB");
        assertThat(r.toString()).doesNotContain("c@d.test");
        assertThat(STUB.fetchTicket("T9")).isNull();
        STUB.updateTicketFields("T9", Map.of("caseNo", "CS1"));
        STUB.deleteConversation("T9");
    }

    /**
     * 测试替身（平台 SPI 计划 M2）：方法与迁移前的 {@code StubSupportProvider} 同名，内部经真实运行时调接入包。每个替身一个只装了 {@code support-stub}
     * 包的运行时（连接 {@code support-stub} 的密钥与时间窗取构造参数），JVM 退出时关闭。
     */
    static final class StubSupportProvider {

        private final SupportProvider adapter;
        private final SharedSecretSigner signer;

        StubSupportProvider(String secret, long toleranceSeconds, Clock clock) {
            this.signer = new SharedSecretSigner(secret, Duration.ofSeconds(toleranceSeconds));
            this.adapter = new SupportSpiAdapter(runtime(secret, toleranceSeconds, clock), "STUB", "vsmall.2c");
        }

        String code() {
            return adapter.code();
        }

        SupportProvider.ParsedTicketWebhook parseWebhook(Map<String, String> headers, byte[] body) {
            return adapter.parseWebhook(headers, body);
        }

        SupportToolApi.SidebarRequest verifySidebar(Map<String, String> headers, byte[] body) {
            return adapter.verifySidebar(headers, body);
        }

        SupportToolApi.TicketSnapshot fetchTicket(String ticketId) {
            return adapter.fetchTicket(ticketId);
        }

        void updateTicketFields(String ticketId, Map<String, String> fields) {
            adapter.updateTicketFields(ticketId, fields);
        }

        void deleteConversation(String ticketId) {
            adapter.deleteConversation(ticketId);
        }

        String sign(String timestamp, byte[] body) {
            return signer.sign(timestamp, body);
        }

        private static SpiInvoker runtime(String secret, long toleranceSeconds, Clock clock) {
            try {
                // 上下文到 JVM 退出才关闭，目录建在 target 下（随 clean 与 worktree 清掉），不留在系统临时目录
                Path target = Path.of("target").toAbsolutePath();
                Path plugins = Files.createTempDirectory(target, "support-stub-plugins");
                copy(Path.of("target/payment-plugins/support-stub").toAbsolutePath(), plugins.resolve("support-stub"));
                Map<String, Object> props = new HashMap<>();
                props.put("shop.spi.plugins-dir", plugins.toString());
                props.put(
                        "shop.spi.work-dir",
                        Files.createTempDirectory(target, "support-stub-work").toString());
                props.put("shop.biz.identities[vsmall.2c].capabilities.support.providers[0]", "stub");
                props.put(
                        "shop.biz.identities[vsmall.2c].capabilities.support.settings.stub.connection", "support-stub");
                props.put("shop.biz.connections.support-stub.provider", "stub");
                props.put("shop.biz.connections.support-stub.credentials.secret", "env:SUPPORT_TEST_SECRET");
                props.put(
                        "shop.biz.connections.support-stub.settings.tolerance-seconds",
                        String.valueOf(toleranceSeconds));
                props.put("shop.biz.default-connections.support.stub", "support-stub");
                props.put("SUPPORT_TEST_SECRET", secret);
                AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
                ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("stub-support-test", props));
                ctx.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);
                ctx.registerBean(Clock.class, () -> clock);
                ctx.register(SpiRuntimeConfiguration.class);
                ctx.refresh();
                ctx.registerShutdownHook();
                return ctx.getBean(SpiInvoker.class);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private static void copy(Path from, Path to) throws IOException {
            try (Stream<Path> files = Files.walk(from)) {
                for (Path f : (Iterable<Path>) files::iterator) {
                    Path target = to.resolve(from.relativize(f).toString());
                    if (Files.isDirectory(f)) {
                        Files.createDirectories(target);
                    } else {
                        Files.copy(f, target);
                    }
                }
            }
        }
    }

    static void invalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CHANNEL_OPEN_SIGNATURE_INVALID");
    }
}
