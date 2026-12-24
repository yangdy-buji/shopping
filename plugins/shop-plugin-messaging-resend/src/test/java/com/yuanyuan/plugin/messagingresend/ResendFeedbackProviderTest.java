package com.yuanyuan.plugin.messagingresend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.FeedbackBatch;
import com.yuanyuan.spi.messaging.FeedbackRequest;
import com.yuanyuan.spi.messaging.MailFeedback;
import com.yuanyuan.spi.messaging.MessagingReasons;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ResendFeedbackProviderTest {

    private final ResendFeedbackProvider provider = new ResendFeedbackProvider();
    private final CallContext ctx = TckCallContexts.of(Map.of("signingSecret", ResendWebhooks.SECRET), Map.of());

    @Test
    void svixPublishedVectorVerifies() {
        // Resend / Svix 文档里的示例：密钥、id、时间戳、正文与签名
        String verdict = SvixSignature.verify(
                "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw",
                "msg_p5jXN8AQM9LWM0D4loKWxJek",
                "1614265330",
                "v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=",
                "{\"test\": 2432232314}".getBytes(StandardCharsets.UTF_8),
                Instant.ofEpochSecond(1614265330));
        assertThat(verdict).isNull();
    }

    @Test
    void anyOfSeveralSignaturesMayMatchDuringKeyRotation() {
        String body = ResendWebhooks.complained("a@example.test");
        Map<String, String> h = new HashMap<>(ResendWebhooks.headers(ResendWebhooks.KEY, "msg_1", Instant.now(), body));
        h.put("svix-signature", "v1,AAAA v1a,BBBB " + h.get("svix-signature"));
        FeedbackBatch batch = provider.feedback().orElseThrow().parse(ctx, request(h, body));
        assertThat(batch.items()).hasSize(1);
    }

    @Test
    void staleTimestampIsRejected() {
        String body = ResendWebhooks.complained("a@example.test");
        Map<String, String> h = ResendWebhooks.headers(
                ResendWebhooks.KEY, "msg_1", Instant.now().minusSeconds(600), body);
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.feedback().orElseThrow().parse(ctx, request(h, body)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(MessagingReasons.FEEDBACK_SIGNATURE_INVALID);
    }

    @Test
    void displayNameAddressesAreUnwrappedAndEveryRecipientCounts() {
        String body = """
                {"type":"email.bounced","data":{"email_id":"em_1","to":["Pat <pat@example.test>","lee@example.test"],\
                "bounce":{"type":"Permanent"}}}""";
        FeedbackBatch batch = provider.feedback()
                .orElseThrow()
                .parse(ctx, request(ResendWebhooks.headers(ResendWebhooks.KEY, "msg_2", Instant.now(), body), body));
        assertThat(batch.eventId()).isEqualTo("msg_2");
        assertThat(batch.eventType()).isEqualTo("email.bounced");
        assertThat(batch.items())
                .extracting(MailFeedback::address)
                .containsExactly("pat@example.test", "lee@example.test");
        assertThat(batch.items()).allSatisfy(i -> {
            assertThat(i.type()).isEqualTo(MailFeedback.Type.HARD_BOUNCE);
            assertThat(i.providerMessageId()).isEqualTo("em_1");
        });
    }

    @Test
    void deliveredAndNonJsonBodies() {
        String delivered = ResendWebhooks.delivered("a@example.test");
        assertThat(provider.feedback()
                        .orElseThrow()
                        .parse(
                                ctx,
                                request(
                                        ResendWebhooks.headers(ResendWebhooks.KEY, "msg_3", Instant.now(), delivered),
                                        delivered))
                        .items())
                .isEmpty();
        String notJson = "not json";
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.feedback()
                        .orElseThrow()
                        .parse(
                                ctx,
                                request(
                                        ResendWebhooks.headers(ResendWebhooks.KEY, "msg_4", Instant.now(), notJson),
                                        notJson)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
    }

    private static FeedbackRequest request(Map<String, String> headers, String body) {
        return new FeedbackRequest(headers, body.getBytes(StandardCharsets.UTF_8));
    }
}
