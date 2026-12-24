package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.events.channel.messaging.ChannelMailFeedbackEvent;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** 退信与投诉回调写抑制名单：范围 ALL、按事件里的哈希写，与发送前校验用的哈希同一算法。 */
class MailFeedbackListenerTest {

    static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    final SuppressionMapper mapper = mock(SuppressionMapper.class);
    final MailFeedbackListener listener = new MailFeedbackListener(mapper, Clock.fixed(NOW, ZoneOffset.UTC));

    static ChannelMailFeedbackEvent event(String type, String hash) {
        return new ChannelMailFeedbackEvent("e1", "resend:msg_1", NOW, "resend", "msg_1", type, hash, "em_1", null);
    }

    @Test
    void hardBounceAndComplaintAreSuppressedForAllMail() {
        String hash = Hashes.emailHash("buyer@example.test");
        listener.on(event("HARD_BOUNCE", hash));
        listener.on(event("COMPLAINT", hash));
        LocalDateTime at = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        verify(mapper).addAllScope("EMAIL", hash, "HARD_BOUNCE", at);
        verify(mapper).addAllScope("EMAIL", hash, "COMPLAINT", at);
        // 与发送日志、发送前校验用同一个哈希
        assertThat(NotificationSendService.addressHash(MessageChannel.EMAIL, "buyer@example.test"))
                .isEqualTo(hash);
    }

    @Test
    void unknownTypesAndBlankHashesAreIgnored() {
        listener.on(event("SOFT_BOUNCE", Hashes.emailHash("a@example.test")));
        listener.on(event("HARD_BOUNCE", ""));
        verify(mapper, never()).addAllScope(anyString(), anyString(), anyString(), any());
    }
}
