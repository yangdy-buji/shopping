package com.yuanyuan.plugin.messagingses;

import com.yuanyuan.spi.messaging.FeedbackRequest;
import com.yuanyuan.spi.tck.messaging.MailFeedbackTck;
import java.nio.file.Files;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

/** 消息契约 1.1 回调端口 TCK（在 package 之后的 plugin-tck 执行里跑真实包；「SNS」是本机的 {@link FakeSns}）。 */
class SesMailFeedbackTckTest extends MailFeedbackTck {

    private FakeSns sns;

    @BeforeAll
    void startSns() throws Exception {
        sns = new FakeSns(Files.createTempDirectory("fake-sns"));
    }

    @AfterAll
    void stopSns() {
        sns.close();
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of();
    }

    @Override
    protected Map<String, String> settings() {
        return sns.settings();
    }

    @Override
    protected FeedbackRequest signed(Kind kind) {
        String event =
                switch (kind) {
                    case HARD_BOUNCE -> FakeSns.bounce(RECIPIENT, "Permanent");
                    case COMPLAINT -> FakeSns.complaint(RECIPIENT);
                    case IGNORED -> FakeSns.bounce(RECIPIENT, "Transient");
                };
        return request(event, true, false);
    }

    @Override
    protected FeedbackRequest signedWithWrongKey() {
        return request(FakeSns.bounce(RECIPIENT, "Permanent"), true, true);
    }

    @Override
    protected FeedbackRequest unsigned() {
        return request(FakeSns.bounce(RECIPIENT, "Permanent"), false, false);
    }

    private FeedbackRequest request(String event, boolean signedBody, boolean wrongKey) {
        try {
            return new FeedbackRequest(
                    Map.of("x-amz-sns-message-type", "Notification"),
                    sns.notification("sns-tck-1", event, wrongKey ? sns.otherKey : sns.key, signedBody));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
