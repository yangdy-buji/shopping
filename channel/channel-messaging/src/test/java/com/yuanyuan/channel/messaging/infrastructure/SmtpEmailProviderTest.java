package com.yuanyuan.channel.messaging.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;

/** 附加邮件头（RFC 8058）与营销发件人（变更 iteration-5 #154）。 */
class SmtpEmailProviderTest {

    JavaMailSender mail = mock(JavaMailSender.class);

    MimeMessage send(SmtpEmailProvider provider, OutboundMessage m) {
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        provider.send(m);
        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        return sent.getValue();
    }

    @Test
    void promotionalMailCarriesHeadersAndTheMarketingSender() throws Exception {
        MimeMessage m = send(
                new SmtpEmailProvider(mail, "Shop <system@x.test>", "Shop <deals@news.x.test>"),
                new OutboundMessage(
                        MessageChannel.EMAIL,
                        "a@example.com",
                        "s",
                        "b",
                        null,
                        Map.of(
                                "List-Unsubscribe",
                                "<https://www.x.test/u?token=1>",
                                "List-Unsubscribe-Post",
                                "List-Unsubscribe=One-Click"),
                        true));
        assertThat(m.getHeader("List-Unsubscribe", null)).isEqualTo("<https://www.x.test/u?token=1>");
        assertThat(m.getHeader("List-Unsubscribe-Post", null)).isEqualTo("List-Unsubscribe=One-Click");
        assertThat(m.getFrom()[0].toString()).contains("deals@news.x.test");
    }

    @Test
    void transactionalMailKeepsTheDefaultSender() throws Exception {
        MimeMessage m = send(
                new SmtpEmailProvider(mail, "Shop <system@x.test>", "Shop <deals@news.x.test>"),
                OutboundMessage.email("a@example.com", "s", "b"));
        assertThat(m.getFrom()[0].toString()).contains("system@x.test");
        assertThat(m.getHeader("List-Unsubscribe", null)).isNull();
    }

    @Test
    void marketingSenderFallsBackWhenNotConfigured() throws Exception {
        MimeMessage m = send(
                new SmtpEmailProvider(mail, "Shop <system@x.test>", ""),
                new OutboundMessage(MessageChannel.EMAIL, "a@example.com", "s", "b", null, Map.of(), true));
        assertThat(m.getFrom()[0].toString()).contains("system@x.test");
    }

    @Test
    void headerValuesCannotInjectNewLines() {
        assertThat(SmtpEmailProvider.singleLine("<u>\r\nBcc: x@y")).isEqualTo("<u> Bcc: x@y");
    }
}
