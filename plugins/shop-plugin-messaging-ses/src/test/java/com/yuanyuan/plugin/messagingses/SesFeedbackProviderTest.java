package com.yuanyuan.plugin.messagingses;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.FeedbackBatch;
import com.yuanyuan.spi.messaging.FeedbackRequest;
import com.yuanyuan.spi.messaging.MessagingReasons;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SesFeedbackProviderTest {

    @TempDir
    Path dir;

    FakeSns sns;
    final SesFeedbackProvider provider = new SesFeedbackProvider();

    @BeforeAll
    void start() throws Exception {
        sns = new FakeSns(dir);
    }

    @AfterAll
    void stop() {
        sns.close();
    }

    CallContext ctx(Map<String, String> settings) {
        return TckCallContexts.of(Map.of(), settings);
    }

    FeedbackBatch parse(Map<String, String> settings, byte[] body) {
        return provider.feedback().orElseThrow().parse(ctx(settings), new FeedbackRequest(Map.of(), body));
    }

    @Test
    void subscriptionConfirmationIsVerifiedAndConfirmed() throws Exception {
        int before = sns.confirmations.get();
        FeedbackBatch b = parse(sns.settings(), sns.subscriptionConfirmation("sub-1"));
        assertThat(b.items()).isEmpty();
        assertThat(sns.confirmations.get()).isEqualTo(before + 1);
    }

    @Test
    void certificateIsFetchedOncePerUrl() throws Exception {
        int before = sns.certificateFetches.get();
        parse(sns.settings(), sns.notification("n-1", FakeSns.complaint("a@example.test"), sns.key, true));
        parse(sns.settings(), sns.notification("n-2", FakeSns.complaint("b@example.test"), sns.key, true));
        assertThat(sns.certificateFetches.get() - before).isLessThanOrEqualTo(1);
    }

    @Test
    void anotherTopicIsRejected() throws Exception {
        Map<String, String> s = new HashMap<>(sns.settings());
        s.put("topic-arn", "arn:aws:sns:us-east-1:000000000000:someone-else");
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> parse(s, sns.notification("n-3", FakeSns.complaint("a@example.test"), sns.key, true)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(e.reasonCode()).contains(MessagingReasons.FEEDBACK_SIGNATURE_INVALID);
    }

    @Test
    void certificatesOutsideAwsAreNeverFetchedByDefault() throws Exception {
        // 生产缺省：只信 https 的 sns.*.amazonaws.com；指向本机的证书地址直接拒绝，不发请求
        int before = sns.certificateFetches.get();
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> parse(
                        Map.of("topic-arn", FakeSns.TOPIC),
                        sns.notification("n-4", FakeSns.complaint("a@example.test"), sns.key, true)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(sns.certificateFetches.get()).isEqualTo(before);
        assertThat(java.util.regex.Pattern.compile(SesFeedbackProvider.DEFAULT_CERT_HOST)
                        .matcher("sns.us-east-1.amazonaws.com")
                        .matches())
                .isTrue();
        assertThat(java.util.regex.Pattern.compile(SesFeedbackProvider.DEFAULT_CERT_HOST)
                        .matcher("sns.us-east-1.amazonaws.com.evil.test")
                        .matches())
                .isFalse();
    }

    @Test
    void deliveryEventsAndNonJsonAreHandled() throws Exception {
        String delivery = """
                {"eventType":"Delivery","mail":{"messageId":"m-1"},"delivery":{"recipients":["a@example.test"]}}""";
        assertThat(parse(sns.settings(), sns.notification("n-5", delivery, sns.key, true))
                        .items())
                .isEmpty();
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> parse(sns.settings(), "nope".getBytes(StandardCharsets.UTF_8)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
    }
}
