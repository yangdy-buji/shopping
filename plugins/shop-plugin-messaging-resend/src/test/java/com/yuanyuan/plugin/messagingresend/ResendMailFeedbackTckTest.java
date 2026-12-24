package com.yuanyuan.plugin.messagingresend;

import com.yuanyuan.spi.messaging.FeedbackRequest;
import com.yuanyuan.spi.tck.messaging.MailFeedbackTck;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

/** 消息契约 1.1 回调端口 TCK（在 package 之后的 plugin-tck 执行里跑真实包）。 */
class ResendMailFeedbackTckTest extends MailFeedbackTck {

    @Override
    protected Map<String, String> credentials() {
        return Map.of("signingSecret", ResendWebhooks.SECRET);
    }

    @Override
    protected Map<String, String> settings() {
        return Map.of();
    }

    @Override
    protected FeedbackRequest signed(Kind kind) {
        String body =
                switch (kind) {
                    case HARD_BOUNCE -> ResendWebhooks.bounced(RECIPIENT, "Permanent");
                    case COMPLAINT -> ResendWebhooks.complained(RECIPIENT);
                    case IGNORED -> ResendWebhooks.bounced(RECIPIENT, "Temporary");
                };
        return request(ResendWebhooks.KEY, body);
    }

    @Override
    protected FeedbackRequest signedWithWrongKey() {
        return request(ResendWebhooks.OTHER_KEY, ResendWebhooks.bounced(RECIPIENT, "Permanent"));
    }

    @Override
    protected FeedbackRequest unsigned() {
        return new FeedbackRequest(
                Map.of(), ResendWebhooks.bounced(RECIPIENT, "Permanent").getBytes(StandardCharsets.UTF_8));
    }

    private static FeedbackRequest request(byte[] key, String body) {
        return new FeedbackRequest(
                ResendWebhooks.headers(key, "msg_tck_1", Instant.now(), body), body.getBytes(StandardCharsets.UTF_8));
    }
}
