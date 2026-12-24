package com.yuanyuan.channel.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;

import com.yuanyuan.channel.messaging.api.MailFeedbackApi;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.events.channel.messaging.ChannelMailFeedbackEvent;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.SpiRuntimeConfiguration;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 邮件退信与投诉回调（消息契约 1.1）：messaging-resend 从正式产物 zip（{@code target/payment-plugins}）加载，经运行时按 code 与连接定向调用回调端口验签，
 * {@link MailFeedbackService} 为每个地址发布只带哈希的 {@link ChannelMailFeedbackEvent}；验签失败、未登记的连接一律按验签失败拒绝。
 */
class MailFeedbackPackageIntegrationTest {

    static final byte[] KEY = "it-resend-signing-key-0123456789".getBytes(StandardCharsets.UTF_8);
    static final String SECRET = "whsec_" + Base64.getEncoder().encodeToString(KEY);
    static final String ADDRESS = "Private.Buyer@example.test";

    @TempDir
    Path tmp;

    static class Captured {
        final List<ChannelMailFeedbackEvent> events = new ArrayList<>();

        @EventListener
        void on(ChannelMailFeedbackEvent e) {
            events.add(e);
        }
    }

    ApplicationContextRunner runtime() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SpiRuntimeConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(
                        TransactionTemplate.class,
                        () -> new TransactionTemplate(mock(PlatformTransactionManager.class)))
                .withBean(Captured.class, Captured::new)
                .withBean(MailFeedbackService.class)
                .withPropertyValues(
                        "shop.spi.plugins-dir="
                                + Path.of("target/payment-plugins").toAbsolutePath(),
                        "shop.spi.work-dir=" + tmp.resolve("work"),
                        "shop.biz.connections.resend-main.provider=resend",
                        "shop.biz.connections.resend-main.credentials.signingSecret=env:FEEDBACK_IT_SECRET",
                        "shop.biz.default-connections.messaging.resend=resend-main",
                        "FEEDBACK_IT_SECRET=" + SECRET);
    }

    @Test
    void packageIsLoadedAndAHardBounceBecomesAHashedEvent() {
        runtime().run(ctx -> {
            assertThat(ctx.getBean(SpiInvoker.class).packages())
                    .filteredOn(p -> p.code().equals("messaging-resend"))
                    .singleElement()
                    .satisfies(p -> assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE));
            String body = """
                    {"type":"email.bounced","data":{"email_id":"em_1","to":["%s"],"bounce":{"type":"Permanent"}}}""".formatted(ADDRESS);
            MailFeedbackApi.FeedbackAck ack = ctx.getBean(MailFeedbackApi.class)
                    .receive("Resend", "resend-main", signed("msg_1", body), bytes(body));
            assertThat(ack.status()).isEqualTo("PUBLISHED");
            assertThat(ack.count()).isEqualTo(1);
            List<ChannelMailFeedbackEvent> events = ctx.getBean(Captured.class).events;
            assertThat(events).singleElement().satisfies(e -> {
                assertThat(e.provider()).isEqualTo("resend");
                assertThat(e.channelEventId()).isEqualTo("msg_1");
                assertThat(e.feedbackType()).isEqualTo("HARD_BOUNCE");
                assertThat(e.addressHash()).isEqualTo(Hashes.emailHash(ADDRESS));
                assertThat(e.providerMessageId()).isEqualTo("em_1");
                assertThat(e.toString()).doesNotContain("example.test");
            });
        });
    }

    @Test
    void deliveredEventsAreIgnoredAndBadSignaturesOrUnknownConnectionsAreRejected() {
        runtime().run(ctx -> {
            MailFeedbackApi api = ctx.getBean(MailFeedbackApi.class);
            String delivered = """
                    {"type":"email.delivered","data":{"email_id":"em_2","to":["%s"]}}""".formatted(ADDRESS);
            assertThat(api.receive("resend", "resend-main", signed("msg_2", delivered), bytes(delivered))
                            .status())
                    .isEqualTo("IGNORED");

            String complaint = """
                    {"type":"email.complained","data":{"email_id":"em_3","to":["%s"]}}""".formatted(ADDRESS);
            Map<String, String> headers = signed("msg_3", complaint);
            BizException tampered = catchThrowableOfType(
                    BizException.class,
                    () -> api.receive("resend", "resend-main", headers, bytes(complaint.replace("em_3", "em_4"))));
            assertThat(tampered.code()).isEqualTo(MessagingError.CHANNEL_MESSAGING_WEBHOOK_SIGNATURE_INVALID.code());
            assertThat(tampered.getMessage()).doesNotContain("example.test");

            BizException unknown = catchThrowableOfType(
                    BizException.class, () -> api.receive("resend", "nope", headers, bytes(complaint)));
            assertThat(unknown.code()).isEqualTo(MessagingError.CHANNEL_MESSAGING_WEBHOOK_SIGNATURE_INVALID.code());
            assertThat(ctx.getBean(Captured.class).events).isEmpty();
        });
    }

    static Map<String, String> signed(String id, String body) throws Exception {
        String ts = Long.toString(Instant.now().getEpochSecond());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
        String sig = Base64.getEncoder()
                .encodeToString(mac.doFinal((id + "." + ts + "." + body).getBytes(StandardCharsets.UTF_8)));
        return Map.of("svix-id", id, "svix-timestamp", ts, "svix-signature", "v1," + sig);
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
