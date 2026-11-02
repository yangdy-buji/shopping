package com.yuanyuan.channel.open.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.open.api.SupportToolApi;
import com.yuanyuan.channel.open.domain.SharedSecretSigner;
import com.yuanyuan.channel.open.domain.SupportProvider;
import com.yuanyuan.common.BizException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 通用桩：共享密钥 HMAC + 时间窗验签，通用 JSON 标准化，toString 不泄露邮箱。 */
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

    static void invalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("CHANNEL_OPEN_SIGNATURE_INVALID");
    }
}
