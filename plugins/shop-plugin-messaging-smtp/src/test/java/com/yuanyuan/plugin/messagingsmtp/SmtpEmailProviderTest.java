package com.yuanyuan.plugin.messagingsmtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.spi.messaging.EmailMessage;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 附加邮件头（RFC 8058）与营销发件人（变更 iteration-5 #154）。
 *
 * <p>平台 SPI 计划 M1：由平台 channel-messaging 的同名测试搬来，断言不变；只改构造方式——发信器替身由 Spring {@code JavaMailSender} 换成包内的
 * {@link MailSender}，发件人由构造参数换成连接参数（{@link SmtpTestContexts}），消息由 {@code OutboundMessage} 换成契约的 {@link EmailMessage}。
 */
class SmtpEmailProviderTest {

    MailSender mail = mock(MailSender.class);

    MimeMessage send(SmtpEmailProvider provider, String from, String marketingFrom, EmailMessage m) {
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        provider.send(SmtpTestContexts.ctx(from, marketingFrom), m);
        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        return sent.getValue();
    }

    SmtpEmailProvider provider() {
        return new SmtpEmailProvider(ctx -> mail);
    }

    @Test
    void promotionalMailCarriesHeadersAndTheMarketingSender() throws Exception {
        MimeMessage m = send(
                provider(),
                "Shop <system@x.test>",
                "Shop <deals@news.x.test>",
                new EmailMessage(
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
                provider(),
                "Shop <system@x.test>",
                "Shop <deals@news.x.test>",
                new EmailMessage("a@example.com", "s", "b", null, Map.of(), false));
        assertThat(m.getFrom()[0].toString()).contains("system@x.test");
        assertThat(m.getHeader("List-Unsubscribe", null)).isNull();
    }

    @Test
    void marketingSenderFallsBackWhenNotConfigured() throws Exception {
        MimeMessage m = send(
                provider(),
                "Shop <system@x.test>",
                "",
                new EmailMessage("a@example.com", "s", "b", null, Map.of(), true));
        assertThat(m.getFrom()[0].toString()).contains("system@x.test");
    }

    @Test
    void headerValuesCannotInjectNewLines() {
        assertThat(SmtpEmailProvider.singleLine("<u>\r\nBcc: x@y")).isEqualTo("<u> Bcc: x@y");
    }
}
