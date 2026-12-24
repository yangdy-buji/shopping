package com.yuanyuan.notification.application;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.events.channel.messaging.ChannelMailFeedbackEvent;
import com.yuanyuan.notification.api.SuppressionApi;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 邮件退信与投诉回调（消息契约 1.1；通知与统计 §3、§4）：channel-messaging 验签后发布 {@link ChannelMailFeedbackEvent}（只带邮箱哈希），这里按哈希写抑制名单，
 * 范围 ALL（事务类邮件也不再发，覆盖已有的退订记录）。写入幂等（同一地址重复回调只更新原因），所以不按 eventId 去重。
 */
@Component
class MailFeedbackListener {

    private static final Logger log = LoggerFactory.getLogger(MailFeedbackListener.class);

    private final SuppressionMapper suppression;
    private final Clock clock;

    MailFeedbackListener(SuppressionMapper suppression, Clock clock) {
        this.suppression = suppression;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(ChannelMailFeedbackEvent e) {
        SuppressionApi.Reason reason =
                switch (e.feedbackType()) {
                    case "HARD_BOUNCE" -> SuppressionApi.Reason.HARD_BOUNCE;
                    case "COMPLAINT" -> SuppressionApi.Reason.COMPLAINT;
                    default -> null;
                };
        if (reason == null || e.addressHash() == null || e.addressHash().isBlank()) {
            log.warn("mail feedback ignored: provider={} type={}", e.provider(), e.feedbackType());
            return;
        }
        suppression.addAllScope(
                MessageChannel.EMAIL.name(),
                e.addressHash(),
                reason.name(),
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        log.info("address suppressed: provider={} event={} reason={}", e.provider(), e.channelEventId(), reason);
    }
}
