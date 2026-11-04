package com.yuanyuan.user.application;

import com.yuanyuan.notification.api.MarketingConsentGateway;
import com.yuanyuan.notification.api.NotificationPreferenceApi.Evidence;
import com.yuanyuan.user.api.ConsentApi;
import com.yuanyuan.user.api.ConsentPurpose;
import com.yuanyuan.user.api.ConsentSource;
import com.yuanyuan.user.api.ConsentStatus;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 通知模块写营销同意的入口（依赖倒置，接口在 notification.api，设计“通知模块调用 ConsentApi.record”，变更 iteration-5 #150）：
 * 同意 → GRANTED；退订或关闭 → WITHDRAWN（撤回与“从未同意”的 DENIED 区分，consent_record 留证）。
 */
@Component
class UserMarketingConsentGateway implements MarketingConsentGateway {

    private final ConsentApi consents;

    UserMarketingConsentGateway(ConsentApi consents) {
        this.consents = consents;
    }

    @Override
    public void record(ConsentWrite w) {
        Evidence ev = w.evidence();
        consents.record(new ConsentApi.RecordConsentCommand(
                null,
                ConsentApi.SUBJECT_USER,
                String.valueOf(w.userId()),
                purpose(w.channel()),
                w.granted() ? ConsentStatus.GRANTED : ConsentStatus.WITHDRAWN,
                SOURCE_UNSUBSCRIBE_LINK.equals(w.source()) ? ConsentSource.UNSUBSCRIBE_LINK : ConsentSource.FORM,
                w.textVersion(),
                ev == null ? null : ev.ip(),
                ev == null ? null : ev.userAgent()));
    }

    @Override
    public Optional<Boolean> current(long userId, String channel) {
        ConsentStatus status = consents.current(ConsentApi.SUBJECT_USER, String.valueOf(userId))
                .get(purpose(channel));
        return status == null ? Optional.empty() : Optional.of(status == ConsentStatus.GRANTED);
    }

    private static ConsentPurpose purpose(String channel) {
        return "SMS".equals(channel) ? ConsentPurpose.MARKETING_SMS : ConsentPurpose.MARKETING_EMAIL;
    }
}
