package com.yuanyuan.channel.messaging.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.common.BizException;
import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.net.ConnectException;
import java.util.Map;
import java.util.Properties;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

/** SMTP 失败分类（变更 iteration-5 #302）。真实 JavaMail 路径见 app 的 NotificationRetryIntegrationTest。 */
class SmtpFailuresTest {

    static final String ADDRESS = "secret.person@example.com";

    static MailSendException sendFailure(Exception nested) {
        return new MailSendException(Map.of(mock(MimeMessage.class), nested));
    }

    static InternetAddress address() throws AddressException {
        return new InternetAddress(ADDRESS);
    }

    static SMTPAddressFailedException rcpt(int code) throws AddressException {
        return new SMTPAddressFailedException(address(), "RCPT TO", code, code + " no " + ADDRESS);
    }

    static SMTPSendFailedException data(int code) {
        return new SMTPSendFailedException(
                "DATA", code, code + " rejected", null, new Address[0], new Address[0], new Address[0]);
    }

    SmtpFailures.Kind kind(Exception e) {
        return SmtpFailures.classify(e).kind();
    }

    @Test
    void fiveHundredsAreTerminal() throws Exception {
        assertThat(kind(sendFailure(rcpt(550)))).isEqualTo(SmtpFailures.Kind.PERMANENT);
        assertThat(SmtpFailures.classify(sendFailure(rcpt(550))).returnCode()).isEqualTo(550);
        assertThat(kind(sendFailure(data(554)))).isEqualTo(SmtpFailures.Kind.PERMANENT);
        assertThat(kind(sendFailure(new SMTPSenderFailedException(address(), "MAIL FROM", 553, "553 no"))))
                .isEqualTo(SmtpFailures.Kind.PERMANENT);
    }

    @Test
    void addressFailureNestedInsideSendFailedIsFound() throws Exception {
        SendFailedException outer = new SendFailedException("Invalid Addresses", rcpt(550));
        assertThat(kind(sendFailure(outer))).isEqualTo(SmtpFailures.Kind.PERMANENT);
    }

    @Test
    void fourHundredsAreTemporary() throws Exception {
        assertThat(kind(sendFailure(rcpt(450)))).isEqualTo(SmtpFailures.Kind.TEMPORARY);
        assertThat(kind(sendFailure(data(454)))).isEqualTo(SmtpFailures.Kind.TEMPORARY);
        assertThat(kind(sendFailure(data(421)))).isEqualTo(SmtpFailures.Kind.TEMPORARY);
    }

    @Test
    void connectionFailuresAreTemporary() {
        MessagingException connect = new MessagingException("Could not connect", new ConnectException("refused"));
        assertThat(kind(sendFailure(connect))).isEqualTo(SmtpFailures.Kind.TEMPORARY);
        assertThat(kind(new MailSendException(
                        "Mail server connection failed", connect, Map.of(mock(MimeMessage.class), connect))))
                .isEqualTo(SmtpFailures.Kind.TEMPORARY);
    }

    @Test
    void authenticationFailureIsTemporaryBecauseItIsAConfigurationProblem() {
        assertThat(kind(new MailAuthenticationException("535 bad credentials"))).isEqualTo(SmtpFailures.Kind.TEMPORARY);
    }

    @Test
    void messageConstructionFailuresAreTerminal() throws Exception {
        assertThat(kind(new MailParseException("bad"))).isEqualTo(SmtpFailures.Kind.PERMANENT);
        assertThat(kind(new MailPreparationException("bad"))).isEqualTo(SmtpFailures.Kind.PERMANENT);
        assertThat(kind(new AddressException("Illegal address", "nope"))).isEqualTo(SmtpFailures.Kind.PERMANENT);
        assertThat(kind(sendFailure(new AddressException("Illegal address", "nope"))))
                .isEqualTo(SmtpFailures.Kind.PERMANENT);
    }

    @Test
    void closeFailureAfterTheMessageWasAcceptedCountsAsDelivered() {
        assertThat(kind(new MailSendException(
                        "Failed to close server connection after message sending", new MessagingException("quit"))))
                .isEqualTo(SmtpFailures.Kind.DELIVERED);
        // 有失败邮件时不算
        assertThat(kind(new MailSendException(
                        "Failed to close server connection after message failures",
                        new MessagingException("quit"),
                        Map.of(mock(MimeMessage.class), new MessagingException("x")))))
                .isEqualTo(SmtpFailures.Kind.TEMPORARY);
    }

    // ---------------------------------------------------------------- 供应商

    SmtpEmailProvider provider(RuntimeException failure) {
        JavaMailSender mail = mock(JavaMailSender.class);
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        doThrow(failure).when(mail).send(org.mockito.ArgumentMatchers.any(MimeMessage.class));
        return new SmtpEmailProvider(mail, "Shop <system@x.test>", "");
    }

    @Test
    void providerThrowsBizExceptionOnPermanentFailure() throws Exception {
        MailSendException failure = sendFailure(rcpt(550));
        assertThatThrownBy(() -> provider(failure).send(OutboundMessage.email(ADDRESS, "s", "b")))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_REJECTED.code());
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    void providerThrowsTemporaryWithoutTheAddressOrTheCause() {
        MailSendException failure = sendFailure(data(454));
        assertThatThrownBy(() -> provider(failure).send(OutboundMessage.email(ADDRESS, "s", "b")))
                .isInstanceOfSatisfying(ChannelTemporaryException.class, e -> {
                    assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_UNAVAILABLE.code());
                    assertThat(e.getMessage()).contains("returnCode=454").doesNotContain("example.com");
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    void providerReturnsAReceiptWhenOnlyTheCloseFailed() {
        MailSendException failure = new MailSendException(
                "Failed to close server connection after message sending", new MessagingException("quit"));
        assertThat(provider(failure)
                        .send(OutboundMessage.email(ADDRESS, "s", "b"))
                        .provider())
                .isEqualTo(SmtpEmailProvider.CODE);
    }

    @Test
    void malformedRecipientIsRejectedWithoutReachingTheServer() {
        MailSendException unused = sendFailure(new MessagingException("x"));
        assertThatThrownBy(() -> provider(unused).send(OutboundMessage.email("not an address", "s", "b")))
                .isInstanceOf(BizException.class);
    }
}
