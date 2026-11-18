package com.yuanyuan.channel.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailMessage;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 消息接入包的平台侧适配（平台 SPI 计划 M1）：模型互转与错误翻译。经运行时与真实包的路径见 app 的 MessagingPackageIntegrationTest。 */
class MessagingSpiAdapterTest {

    @Test
    void outboundMessageMapsOneToOne() {
        OutboundMessage m = new OutboundMessage(
                MessageChannel.EMAIL, "a@example.com", "s", "t", "<p>h</p>", Map.of("List-Unsubscribe", "<u>"), true);
        EmailMessage e = MessagingSpiAdapter.toEmail(m);
        assertThat(e.to()).isEqualTo("a@example.com");
        assertThat(e.subject()).isEqualTo("s");
        assertThat(e.textBody()).isEqualTo("t");
        assertThat(e.htmlBody()).isEqualTo("<p>h</p>");
        assertThat(e.headers()).containsEntry("List-Unsubscribe", "<u>");
        assertThat(e.promotional()).isTrue();
    }

    @Test
    void everySpiFailureIsATemporaryFailureWithoutTheCause() {
        for (SpiException e : new SpiException[] {
            SpiException.retryable("smtp temporary failure: returnCode=454 type=MailSendException"),
            SpiException.authFailed("smtp temporary failure: returnCode=0 type=MailAuthenticationException"),
            SpiException.unsupported("email"),
            SpiException.notSent("rejected before sending: send (concurrency)"),
            SpiException.unknownOutcome("timed out: send", new RuntimeException("x@example.com"))
        }) {
            ChannelTemporaryException t = MessagingSpiAdapter.temporary(e);
            assertThat(t.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_UNAVAILABLE.code());
            assertThat(t.getCause()).isNull();
            assertThat(t.getMessage())
                    .contains(e.kind().name())
                    .contains(e.getMessage())
                    .doesNotContain("x@example.com");
        }
    }

    @Test
    void inboxIsNotAPackageChannel() {
        assertThatThrownBy(() -> new MessagingSpiAdapter(null, MessageChannel.INBOX, "smtp", "vsmall.2c"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void capabilitiesFollowTheChannel() {
        assertThat(new MessagingSpiAdapter(null, MessageChannel.EMAIL, "smtp", "vsmall.2c").capabilities())
                .satisfies(c -> {
                    assertThat(c.subject()).isTrue();
                    assertThat(c.html()).isTrue();
                });
        assertThat(new MessagingSpiAdapter(null, MessageChannel.SMS, "twilio", "vsmall.2c").capabilities())
                .satisfies(c -> {
                    assertThat(c.subject()).isFalse();
                    assertThat(c.html()).isFalse();
                });
    }
}
