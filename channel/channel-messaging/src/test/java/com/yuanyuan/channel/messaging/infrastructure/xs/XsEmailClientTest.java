package com.yuanyuan.channel.messaging.infrastructure.xs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.xs.notification.EmailNotificationPort;
import com.yuanyuan.xs.notification.EmailNotificationRequest;
import com.yuanyuan.xs.notification.EmailNotificationResult;
import com.yuanyuan.xs.notification.R;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

/** xs 邮件客户端（变更 b2b-#40）：映射、错误码分类、RPC 异常、Pandora 未开；假的 xs 照 xs 源码的应答（失败说明回显收件地址）。 */
class XsEmailClientTest {

    static final String ADDRESS = "private.buyer@example.test";
    static final String BODY = "private body 4471";
    static final String IDENTITY = "self.voyageseek.2b";

    final FakeXs xs = new FakeXs();
    final XsEmailClient client = new XsEmailClient(xs);
    final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void captureLogs() {
        logs.start();
        root.addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        root.detachAppender(logs);
    }

    static Map<String, String> settings() {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("from", "VoyageSeek <noreply@voyageseekllc.com>");
        return s;
    }

    static OutboundMessage mail(Map<String, String> headers, String messageNo) {
        return new OutboundMessage(
                MessageChannel.EMAIL,
                "Jane Buyer <" + ADDRESS + ">",
                "Your quote",
                BODY,
                "<p>" + BODY + "</p>",
                headers,
                false,
                IDENTITY,
                messageNo);
    }

    SendReceipt send(String messageNo) {
        return client.send(mail(Map.of("Reply-To", "partners@voyageseekllc.com"), messageNo), settings(), IDENTITY);
    }

    // ---------------------------------------------------------------- 映射

    @Test
    void mapsTheMessageToTheXsRequest() {
        SendReceipt receipt = send("M0A1B2C3D4E5F6A7");

        assertThat(receipt)
                .isEqualTo(new SendReceipt(MessageChannel.EMAIL, "xs-email", "re_shopping-b2b:M0A1B2C3D4E5F6A7"));
        EmailNotificationRequest r = xs.requests.getFirst();
        assertThat(r.getTo()).containsExactly(ADDRESS);
        assertThat(r.getFrom()).isEqualTo("noreply@voyageseekllc.com");
        assertThat(r.getFromName()).isEqualTo("VoyageSeek");
        assertThat(r.getReplyTo()).isEqualTo("partners@voyageseekllc.com");
        assertThat(r.getSubject()).isEqualTo("Your quote");
        assertThat(r.getText()).isEqualTo(BODY);
        assertThat(r.getHtml()).isEqualTo("<p>" + BODY + "</p>");
        assertThat(r.getAppName()).isEqualTo("shopping-b2b");
        assertThat(r.getIdempotencyKey()).isEqualTo("shopping-b2b:M0A1B2C3D4E5F6A7");
        assertThat(r.getMetadata())
                .containsExactly(Map.entry("messageNo", "M0A1B2C3D4E5F6A7"), Map.entry("bizIdentity", IDENTITY));
        assertThat(r.getCc()).isNull();
        assertThat(r.getBcc()).isNull();
    }

    @Test
    void sameMessageNumberGivesTheSameIdempotencyKeyOnEveryAttempt() {
        xs.script = FakeXs.fail("DELIVERY_TIMEOUT");
        catchThrowableOfType(ChannelTemporaryException.class, () -> send("M111"));
        xs.script = FakeXs::ok;
        send("M111");
        assertThat(xs.requests)
                .extracting(EmailNotificationRequest::getIdempotencyKey)
                .containsExactly("shopping-b2b:M111", "shopping-b2b:M111");
    }

    @Test
    void withoutAMessageNumberEachSendGetsItsOwnKeyAndNoMessageNoInMetadata() {
        send(null);
        send(" ");
        assertThat(xs.requests.get(0).getIdempotencyKey()).startsWith("shopping-b2b:x-");
        assertThat(xs.requests.get(0).getIdempotencyKey())
                .isNotEqualTo(xs.requests.get(1).getIdempotencyKey());
        assertThat(xs.requests.get(0).getMetadata()).containsOnlyKeys("bizIdentity");
    }

    @Test
    void appNameBareSenderAndNoReplyToAreHonoured() {
        Map<String, String> s = settings();
        s.put("from", "alert@vsmall.cc");
        s.put("app-name", "shopping-b2b-staging");
        client.send(
                new OutboundMessage(MessageChannel.EMAIL, ADDRESS, "s", BODY, null, Map.of(), false, IDENTITY, "M2"),
                s,
                IDENTITY);

        EmailNotificationRequest r = xs.requests.getFirst();
        assertThat(r.getFrom()).isEqualTo("alert@vsmall.cc");
        assertThat(r.getFromName()).isNull();
        assertThat(r.getTo()).containsExactly(ADDRESS);
        assertThat(r.getReplyTo()).isNull();
        assertThat(r.getHtml()).isNull();
        assertThat(r.getIdempotencyKey()).isEqualTo("shopping-b2b-staging:M2");
    }

    @Test
    void replyToHeaderIsMatchedCaseInsensitivelyAndOtherHeadersAreNotSent() {
        client.send(
                mail(
                        Map.of(
                                "reply-to", "Partners <partners@voyageseekllc.com>\r\n",
                                "List-Unsubscribe", "<https://x/u?t=1>"),
                        "M3"),
                settings(),
                IDENTITY);
        EmailNotificationRequest r = xs.requests.getFirst();
        assertThat(r.getReplyTo()).isEqualTo("partners@voyageseekllc.com");
        assertThat(r.getMetadata().toString())
                .doesNotContain("x/u")
                .doesNotContain(ADDRESS)
                .doesNotContain(BODY);
    }

    @Test
    void aSenderThatIsNotAnAddressIsAConfigurationErrorAndNothingIsSent() {
        for (String from : List.of("", "VoyageSeek", "a b@x")) {
            Map<String, String> s = settings();
            s.put("from", from);
            BizException e =
                    catchThrowableOfType(BizException.class, () -> client.send(mail(Map.of(), "M"), s, IDENTITY));
            assertThat(e.code()).as(from).isEqualTo(MessagingError.CHANNEL_MESSAGING_NO_PROVIDER.code());
        }
        assertThat(xs.requests).isEmpty();
    }

    // ---------------------------------------------------------------- 结果分类

    @ParameterizedTest
    @ValueSource(strings = {"INVALID_ARGUMENT", "DOMAIN_NOT_FOUND", "APP_FORBIDDEN"})
    void terminalErrorCodesAreRejectedWithoutTheEchoedAddress(String code) {
        xs.script = FakeXs.fail(code);
        BizException e = catchThrowableOfType(BizException.class, () -> send("M5"));
        assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_REJECTED.code());
        assertThat(e.getMessage()).doesNotContain(ADDRESS).doesNotContain(BODY);
        assertNoPersonalDataInLogs();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DOMAIN_NOT_CONFIGURED", "DELIVERY_TIMEOUT", "DELIVERY_FAILED", "SOMETHING_NEW"})
    void deliveryErrorsAndUnknownCodesAreTemporary(String code) {
        xs.script = FakeXs.fail(code);
        ChannelTemporaryException e = catchThrowableOfType(ChannelTemporaryException.class, () -> send("M6"));
        assertThat(e.getMessage()).contains(code).doesNotContain(ADDRESS).doesNotContain(BODY);
        assertNoPersonalDataInLogs();
    }

    @Test
    void anErrorCodeThatIsNotAnIdentifierIsNotEchoed() {
        xs.script = r -> R.fail("bad code for " + ADDRESS, "x", null);
        ChannelTemporaryException e = catchThrowableOfType(ChannelTemporaryException.class, () -> send("M8"));
        assertThat(e.getMessage()).contains("errorCode=OTHER").doesNotContain(ADDRESS);
    }

    @Test
    void successWithoutASentMessageIdIsTemporary() {
        for (R<EmailNotificationResult> r : List.of(
                R.<EmailNotificationResult>success(null),
                R.success(new EmailNotificationResult(false, "EMAIL", "x", "re_1", null, null, null)),
                R.success(new EmailNotificationResult(true, "EMAIL", "x", " ", null, null, null)))) {
            xs.script = req -> r;
            assertThat(catchThrowableOfType(ChannelTemporaryException.class, () -> send("M9")))
                    .isNotNull();
        }
        xs.script = req -> null;
        assertThat(catchThrowableOfType(ChannelTemporaryException.class, () -> send("M9")))
                .isNotNull();
    }

    // ---------------------------------------------------------------- RPC 异常与 Pandora

    @Test
    void rpcFailuresAreTemporaryWithoutTheRemoteText() {
        Map<RuntimeException, String> cases = new LinkedHashMap<>();
        cases.put(new ServiceNotFoundException("No provider for ...EmailNotificationPort:1.0"), "no xs provider");
        cases.put(new RpcTimeoutException("timeout after 15000ms"), "timed out");
        cases.put(new IllegalStateException("wrapped", new TimeoutException("15000ms")), "timed out");
        cases.put(new RuntimeException("ErrCode:-401, Client not connected to " + ADDRESS), "RPC failed");
        cases.forEach((failure, expected) -> {
            xs.script = r -> {
                throw failure;
            };
            ChannelTemporaryException e = catchThrowableOfType(ChannelTemporaryException.class, () -> send("M10"));
            assertThat(e.getMessage()).as(failure.toString()).contains(expected).doesNotContain(ADDRESS);
            assertThat(e.getCause()).isNull();
        });
    }

    @Test
    void withoutPandoraTheSendIsTemporaryAndNothingIsCalled() {
        XsEmailClient unwired = new XsEmailClient();
        assertThat(unwired.wired()).isFalse();
        ChannelTemporaryException e = catchThrowableOfType(
                ChannelTemporaryException.class, () -> unwired.send(mail(Map.of(), "M11"), settings(), IDENTITY));
        assertThat(e.code()).isEqualTo(MessagingError.CHANNEL_EMAIL_UNAVAILABLE.code());
        assertThat(e.getMessage()).contains("PANDORA_ENABLED");
        assertThat(client.wired()).isTrue();
        assertThat(client.toString()).isEqualTo("XsEmailClient[xs-email]");
    }

    private void assertNoPersonalDataInLogs() {
        assertThat(logs.list)
                .extracting(ILoggingEvent::getFormattedMessage)
                .noneMatch(m -> m.contains(ADDRESS) || m.contains(BODY) || m.contains("private.buyer"));
    }

    /** 模拟 Light RPC 的找不到 provider（类在 SAR 里，客户端只按类名判断）。 */
    static final class ServiceNotFoundException extends RuntimeException {
        ServiceNotFoundException(String message) {
            super(message);
        }
    }

    static final class RpcTimeoutException extends RuntimeException {
        RpcTimeoutException(String message) {
            super(message);
        }
    }

    /** 假的 xs：按脚本应答，记下请求。 */
    static final class FakeXs implements EmailNotificationPort {
        final List<EmailNotificationRequest> requests = new CopyOnWriteArrayList<>();
        volatile Function<EmailNotificationRequest, R<EmailNotificationResult>> script = FakeXs::ok;

        static R<EmailNotificationResult> ok(EmailNotificationRequest r) {
            return R.success(new EmailNotificationResult(
                    true, "EMAIL", r.getFrom(), "re_" + r.getIdempotencyKey(), null, null, Instant.now()));
        }

        /** 同 xs：错误说明回显收件地址与正文。 */
        static Function<EmailNotificationRequest, R<EmailNotificationResult>> fail(String code) {
            return r -> {
                String echo = code + " for " + r.getTo() + " body " + r.getText();
                return R.fail(
                        code, echo, new EmailNotificationResult(false, "EMAIL", r.getFrom(), null, code, echo, null));
            };
        }

        @Override
        public R<EmailNotificationResult> send(EmailNotificationRequest request) {
            requests.add(request);
            return script.apply(request);
        }
    }
}
