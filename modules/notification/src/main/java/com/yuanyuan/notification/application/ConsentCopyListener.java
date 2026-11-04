package com.yuanyuan.notification.application;

import com.yuanyuan.events.user.ConsentChanged;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.notification.api.RecipientResolver;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 营销同意只读副本（通知与统计 §4）：ConsentChanged(MARKETING_EMAIL / MARKETING_SMS) → notification_preference，按事件时间写入，乱序无害。
 * 账号已注销或不存在时不写（隐私删除后事件才到达，不留下偏好）。其他用途（分析、广告、GPC 涉及的出售与共享）不影响通知。
 */
@Component
class ConsentCopyListener {

    private final PreferenceService preferences;
    private final RecipientResolver recipients;

    ConsentCopyListener(PreferenceService preferences, RecipientResolver recipients) {
        this.preferences = preferences;
        this.recipients = recipients;
    }

    @ApplicationModuleListener
    void on(ConsentChanged e) {
        if (!"USER".equals(e.subjectType())) {
            return;
        }
        PreferenceKey key = switch (e.purpose()) {
            case "MARKETING_EMAIL" -> PreferenceKey.MARKETING_EMAIL;
            case "MARKETING_SMS" -> PreferenceKey.MARKETING_SMS;
            default -> null;
        };
        if (key == null) {
            return;
        }
        long userId = Long.parseLong(e.subjectId());
        if (recipients.resolve(userId).isEmpty()) {
            return;
        }
        preferences.applyConsent(
                userId,
                key,
                "GRANTED".equals(e.status()),
                "WITHDRAWN".equals(e.status()),
                e.source(),
                e.textVersion(),
                LocalDateTime.ofInstant(e.occurredAt(), ZoneOffset.UTC));
    }
}
