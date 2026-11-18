package com.yuanyuan.plugin.supportstub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.support.ParsedTicketWebhook;
import com.yuanyuan.spi.support.SidebarRequest;
import com.yuanyuan.spi.support.SupportReasons;
import com.yuanyuan.spi.support.WebhookRequest;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import com.yuanyuan.spi.tck.support.SupportToolProviderTck;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 通用桩的用例（由平台 {@code channel-open} 的 {@code StubSupportProviderTest} 移植，同一批输入；平台那份搬到 app 后经运行时与适配器跑、断言不变）：
 * 共享密钥 HMAC + 时间窗验签，通用 JSON 标准化，toString 不泄露邮箱。这里断言的是契约分类（包里没有平台的 BizException）。
 */
class StubSupportToolProviderTest {

    static final Instant NOW = SupportToolProviderTck.NOW;
    static final StubSupportToolProvider STUB = new StubSupportToolProvider();
    static final Fixture CTX = new Fixture("s3cret");

    /** 时钟固定在 {@link #NOW} 的上下文（连接参数时间窗 300 秒）。 */
    record Fixture(String secret) {
        CallContext ctx() {
            CallContext base = TckCallContexts.of(Map.of("secret", secret), Map.of("tolerance-seconds", "300"));
            Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
            return new CallContext(
                    base.biz(),
                    base.connection(),
                    base.credentials(),
                    base.tokens(),
                    base.budget(),
                    base.settings(),
                    Deadline.after(clock, Duration.ofMinutes(1)),
                    clock);
        }
    }

    static WebhookRequest signed(String body, long ts) {
        return signedWith("s3cret", body, ts);
    }

    static WebhookRequest signedWith(String secret, String body, long ts) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String t = String.valueOf(ts);
        return new WebhookRequest(
                Map.of(
                        SharedSecretSigner.TIMESTAMP_HEADER,
                        t,
                        SharedSecretSigner.SIGNATURE_HEADER,
                        new SharedSecretSigner(secret, Duration.ofSeconds(300)).sign(t, bytes)),
                bytes);
    }

    @Test
    void parsesTicketCreatedAndMessage() {
        String body = "{\"id\":\"e1\",\"type\":\"message.created\",\"created_at\":\"2026-12-10T17:59:00Z\","
                + "\"ticket\":{\"id\":\"T1\",\"customer_email\":\"a@b.test\",\"buyer_token\":\"tok\",\"order_no\":\"S1\"},"
                + "\"message\":{\"id\":\"m1\",\"from_agent\":true}}";
        ParsedTicketWebhook w = STUB.webhooks().parseWebhook(CTX.ctx(), signed(body, NOW.getEpochSecond()));
        assertThat(w.eventType()).isEqualTo("MESSAGE_CREATED");
        assertThat(w.ticketId()).isEqualTo("T1");
        assertThat(w.messageId()).isEqualTo("m1");
        assertThat(w.fromAgent()).isTrue();
        assertThat(w.buyerToken()).isEqualTo("tok");
        assertThat(w.orderNo()).isEqualTo("S1");
        assertThat(w.occurredAt()).isEqualTo(Instant.parse("2026-12-10T17:59:00Z"));
        assertThat(w.toString()).doesNotContain("a@b.test");
        assertThat(STUB.descriptor().code()).isEqualTo("stub");

        String closed = "{\"id\":\"e2\",\"type\":\"ticket.closed\",\"created_at\":\"bad\",\"ticket\":{\"id\":\"T1\"}}";
        assertThat(STUB.webhooks().parseWebhook(CTX.ctx(), signed(closed, NOW.getEpochSecond())))
                .satisfies(x -> {
                    assertThat(x.eventType()).isEqualTo("TICKET_CLOSED");
                    assertThat(x.occurredAt()).isEqualTo(NOW);
                });
        String other = "{\"id\":\"e3\",\"type\":\"ticket.tagged\",\"ticket\":{\"id\":\"T1\"}}";
        assertThat(STUB.webhooks()
                        .parseWebhook(CTX.ctx(), signed(other, NOW.getEpochSecond()))
                        .eventType())
                .isNull();
        String created = "{\"id\":\"e4\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"T2\"}}";
        assertThat(STUB.webhooks()
                        .parseWebhook(CTX.ctx(), signed(created, NOW.getEpochSecond()))
                        .eventType())
                .isEqualTo("TICKET_CREATED");
    }

    @Test
    void rejectsBadSignatureStaleTimestampAndMalformedPayload() {
        String body = "{\"id\":\"e1\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"T1\"}}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        invalid(
                () -> STUB.webhooks().parseWebhook(CTX.ctx(), new WebhookRequest(Map.of(), bytes)),
                SupportReasons.SIGNATURE_INVALID);
        invalid(
                () -> STUB.webhooks().parseWebhook(CTX.ctx(), signed(body, NOW.getEpochSecond() - 301)),
                SupportReasons.SIGNATURE_INVALID);
        invalid(
                () -> STUB.webhooks().parseWebhook(CTX.ctx(), signed(body, NOW.getEpochSecond() + 301)),
                SupportReasons.SIGNATURE_INVALID);
        invalid(
                () -> STUB.webhooks()
                        .parseWebhook(
                                CTX.ctx(),
                                new WebhookRequest(
                                        Map.of(
                                                SharedSecretSigner.TIMESTAMP_HEADER,
                                                "abc",
                                                SharedSecretSigner.SIGNATURE_HEADER,
                                                "x"),
                                        bytes)),
                SupportReasons.SIGNATURE_INVALID);
        invalid(
                () -> STUB.webhooks()
                        .parseWebhook(
                                CTX.ctx(),
                                new WebhookRequest(
                                        signed(body, NOW.getEpochSecond()).headers(),
                                        "{\"id\":\"tampered\"}".getBytes())),
                SupportReasons.SIGNATURE_INVALID);
        // 17 位秒数超出 Instant 范围：按验签失败
        invalid(
                () -> STUB.webhooks()
                        .parseWebhook(
                                CTX.ctx(),
                                new WebhookRequest(
                                        Map.of(
                                                SharedSecretSigner.TIMESTAMP_HEADER, "99999999999999999",
                                                SharedSecretSigner.SIGNATURE_HEADER, "x"),
                                        bytes)),
                SupportReasons.SIGNATURE_INVALID);
        String noType = "{\"id\":\"e1\"}";
        invalid(
                () -> STUB.webhooks().parseWebhook(CTX.ctx(), signed(noType, NOW.getEpochSecond())),
                SupportReasons.MALFORMED_PAYLOAD);
        String junk = "not json";
        invalid(
                () -> STUB.webhooks().parseWebhook(CTX.ctx(), signed(junk, NOW.getEpochSecond())),
                SupportReasons.MALFORMED_PAYLOAD);
        String longTicket =
                "{\"id\":\"e1\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"" + "x".repeat(65) + "\"}}";
        invalid(
                () -> STUB.webhooks().parseWebhook(CTX.ctx(), signed(longTicket, NOW.getEpochSecond())),
                SupportReasons.FIELD_TOO_LONG);
        String longSidebar = "{\"ticket_id\":\"" + "y".repeat(65) + "\"}";
        invalid(
                () -> STUB.webhooks().verifySidebar(CTX.ctx(), signed(longSidebar, NOW.getEpochSecond())),
                SupportReasons.FIELD_TOO_LONG);
        // 未配置密钥：一律拒绝
        invalid(
                () -> STUB.webhooks().parseWebhook(new Fixture("").ctx(), signed(body, NOW.getEpochSecond())),
                SupportReasons.SIGNATURE_INVALID);
        invalid(
                () -> new SharedSecretSigner("", Duration.ofSeconds(300)).sign("1", bytes),
                SupportReasons.SIGNATURE_INVALID);
    }

    @Test
    void verifiesSidebarAndStubsOutboundCalls() {
        String body =
                "{\"ticket_id\":\"T9\",\"customer_email\":\"c@d.test\",\"buyer_token\":\"tok\",\"order_no\":null}";
        SidebarRequest r = STUB.webhooks().verifySidebar(CTX.ctx(), signed(body, NOW.getEpochSecond()));
        assertThat(r.ticketId()).isEqualTo("T9");
        assertThat(r.orderNo()).isNull();
        assertThat(r.toString()).doesNotContain("c@d.test");
        assertThat(STUB.tickets().orElseThrow().fetchTicket(CTX.ctx(), "T9")).isEmpty();
        STUB.tickets().orElseThrow().updateTicketFields(CTX.ctx(), "T9", Map.of("caseNo", "CS1"), "k1");
        STUB.tickets().orElseThrow().deleteConversation(CTX.ctx(), "T9", "k2");
    }

    @Test
    void signatureCaseAndToleranceSetting() {
        String body = "{\"id\":\"e9\",\"type\":\"ticket.created\",\"ticket\":{\"id\":\"T1\"}}";
        WebhookRequest r = signed(body, NOW.getEpochSecond());
        Map<String, String> upper = Map.of(
                SharedSecretSigner.TIMESTAMP_HEADER, r.headers().get(SharedSecretSigner.TIMESTAMP_HEADER),
                SharedSecretSigner.SIGNATURE_HEADER,
                        r.headers().get(SharedSecretSigner.SIGNATURE_HEADER).toUpperCase());
        assertThat(STUB.webhooks()
                        .parseWebhook(CTX.ctx(), new WebhookRequest(upper, r.body()))
                        .ticketId())
                .isEqualTo("T1");
        assertThat(STUB.descriptor().capabilities())
                .isEqualTo(Set.of("WEBHOOK", "SIDEBAR", "TICKET_READ", "TICKET_WRITE", "CONVERSATION_DELETE"));
    }

    static void invalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(SpiException.class, e -> {
            assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
            assertThat(e.reasonCode()).contains(reason);
        });
    }
}
