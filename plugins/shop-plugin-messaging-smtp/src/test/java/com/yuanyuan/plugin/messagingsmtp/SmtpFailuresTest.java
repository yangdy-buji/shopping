package com.yuanyuan.plugin.messagingsmtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailMessage;
import com.yuanyuan.spi.messaging.MessagingReasons;
import com.yuanyuan.spi.messaging.SendOutcome;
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

/**
 * SMTP 失败分类（变更 iteration-5 #302）。真实 JavaMail 路径见 app 的 NotificationRetryIntegrationTest。
 *
 * <p>平台 SPI 计划 M1：分类用例由平台 channel-messaging 的同名测试搬来，断言不变；只改 import（{@code MailSendException} 等由 Spring 的换成包内移植的同名类型）。
 * 迁移前末尾 4 个「供应商」用例断言的是平台类型（{@code BizException}、{@code ChannelTemporaryException}、回执），搬到 app 的
 * {@code com.yuanyuan.channel.messaging.application.SmtpProviderPathTest}（门面 + 运行时 + 从 zip 加载的本包 + 脚本化 SMTP）；这里另有包这一层的对应用例
 * （契约的 {@link SendOutcome} 与 {@link SpiException}）。
 */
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
    void quotaExhaustedIsTemporaryEvenWith5xx() {
        // SES：554 Message rejected: Daily message quota exceeded；Resend 免费版每天 100 封：按文字识别，不按返回码判死
        SMTPSendFailedException ses = new SMTPSendFailedException(
                "DATA",
                554,
                "554 Message rejected: Daily message quota exceeded.",
                null,
                new Address[0],
                new Address[0],
                new Address[0]);
        assertThat(kind(sendFailure(ses))).isEqualTo(SmtpFailures.Kind.TEMPORARY);
        SMTPSendFailedException rate = new SMTPSendFailedException(
                "DATA",
                550,
                "550 You have reached your daily sending limit",
                null,
                new Address[0],
                new Address[0],
                new Address[0]);
        assertThat(kind(sendFailure(rate))).isEqualTo(SmtpFailures.Kind.TEMPORARY);
        assertThat(kind(sendFailure(data(554))))
                .as("ordinary 5xx stays permanent")
                .isEqualTo(SmtpFailures.Kind.PERMANENT);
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

    // ---------------------------------------------------------------- 包这一层的供应商用例（M1 新增，契约结果）

    SmtpEmailProvider provider(RuntimeException failure) {
        MailSender mail = mock(MailSender.class);
        when(mail.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        doThrow(failure).when(mail).send(org.mockito.ArgumentMatchers.any(MimeMessage.class));
        return new SmtpEmailProvider(ctx -> mail);
    }

    static SendOutcome send(SmtpEmailProvider p, String to) {
        return p.send(
                SmtpTestContexts.ctx("Shop <system@x.test>", ""),
                new EmailMessage(to, "s", "b", null, Map.of(), false));
    }

    @Test
    void permanentFailureIsARejectionWithoutTheAddress() throws Exception {
        SendOutcome outcome = send(provider(sendFailure(rcpt(550))), ADDRESS);
        assertThat(outcome).isInstanceOfSatisfying(SendOutcome.Rejected.class, r -> {
            assertThat(r.reasonCode()).isEqualTo(MessagingReasons.REJECTED);
            assertThat(r.detail()).contains("returnCode=550").doesNotContain("example.com");
        });
    }

    @Test
    void temporaryFailureThrowsRetryableWithoutTheAddressOrTheCause() {
        assertThatThrownBy(() -> send(provider(sendFailure(data(454))), ADDRESS))
                .isInstanceOfSatisfying(SpiException.class, e -> {
                    assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
                    assertThat(e.getMessage()).contains("returnCode=454").doesNotContain("example.com");
                    assertThat(e.getCause()).isNull();
                });
    }

    @Test
    void authenticationFailureThrowsAuthFailed() {
        assertThatThrownBy(() -> send(provider(new MailAuthenticationException("535 bad credentials")), ADDRESS))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED));
    }

    @Test
    void closeFailureAfterSendingIsAccepted() {
        SendOutcome outcome = send(
                provider(new MailSendException(
                        "Failed to close server connection after message sending", new MessagingException("quit"))),
                ADDRESS);
        assertThat(outcome)
                .isInstanceOfSatisfying(
                        SendOutcome.Accepted.class,
                        a -> assertThat(a.providerMessageId()).endsWith("@yuanyuan>"));
    }

    @Test
    void malformedRecipientIsARejection() {
        MailSendException unused = sendFailure(new MessagingException("x"));
        assertThat(send(provider(unused), "not an address")).isInstanceOf(SendOutcome.Rejected.class);
    }
}
