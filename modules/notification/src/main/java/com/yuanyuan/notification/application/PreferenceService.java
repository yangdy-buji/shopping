package com.yuanyuan.notification.application;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.common.BizException;
import com.yuanyuan.notification.api.MarketingConsentGateway;
import com.yuanyuan.notification.api.NotificationError;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.api.SuppressionApi;
import com.yuanyuan.notification.infrastructure.PreferenceMapper;
import com.yuanyuan.notification.infrastructure.PreferenceRow;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * 通知偏好（通知与统计 §4，变更 iteration-5 #150–#157）。两类偏好：
 * <ul>
 *   <li>同意型（营销邮件 / 短信）：consent_state 是唯一来源。写：退订先写副本与抑制名单（即时生效，用户模块暂时不可用也不会再发），再调
 *       {@link MarketingConsentGateway}；同意先调网关再写副本。读：有副本读副本；没有副本（迁移前已注册）时回读用户模块并落副本；都没有视为未同意。</li>
 *   <li>本模块存储（邀评邮件、站内营销提醒、事务类短信）：表中没有记录时取默认值。</li>
 * </ul>
 * 抑制名单联动：撤回同意 → 写 UNSUBSCRIBE（范围 MARKETING，按地址哈希，账号删除后仍有效）；重新同意 → 只清除 UNSUBSCRIBE。
 */
@Service
class PreferenceService implements NotificationPreferenceApi, SuppressionApi {

    static final String BUYER = "BUYER";
    /** 偏好中心的同意文案版本（文案改动时升版，consent_record 留证）。 */
    static final String CONSENT_TEXT_VERSION = "marketing-email-v1";

    static final String SOURCE_ACCOUNT_SETTINGS = "ACCOUNT_SETTINGS";

    private final PreferenceMapper preferences;
    private final SuppressionMapper suppression;
    private final MarketingConsentGateway consents;
    private final RecipientResolver recipients;
    private final UnsubscribeTokens tokens;
    private final Clock clock;

    PreferenceService(
            PreferenceMapper preferences,
            SuppressionMapper suppression,
            MarketingConsentGateway consents,
            RecipientResolver recipients,
            UnsubscribeTokens tokens,
            Clock clock) {
        this.preferences = preferences;
        this.suppression = suppression;
        this.consents = consents;
        this.recipients = recipients;
        this.tokens = tokens;
        this.clock = clock;
    }

    @Override
    public List<PreferenceView> list(long userId) {
        List<PreferenceView> out = new ArrayList<>();
        for (PreferenceKey key : PreferenceKey.values()) {
            PreferenceRow row = rowOrCopy(userId, key);
            out.add(new PreferenceView(
                    key,
                    row == null ? key.defaultOptedIn() : Boolean.TRUE.equals(row.optedIn),
                    key.available(),
                    row == null || row.updatedAt == null ? null : row.updatedAt.toInstant(ZoneOffset.UTC)));
        }
        return out;
    }

    @Override
    public boolean isOptedIn(long userId, PreferenceKey key) {
        PreferenceRow row = rowOrCopy(userId, key);
        return row == null ? key.defaultOptedIn() : Boolean.TRUE.equals(row.optedIn);
    }

    @Override
    public void update(long userId, PreferenceKey key, boolean optedIn, Evidence evidence) {
        if (optedIn && !key.available()) {
            throw new BizException(NotificationError.NOTIFY_PREFERENCE_NOT_AVAILABLE);
        }
        // 账号已注销（邀评邮件的旧令牌仍可点）：隐私删除后不再留下偏好
        if (recipients.resolve(userId).isEmpty()) {
            return;
        }
        change(userId, key, optedIn, MarketingConsentGateway.SOURCE_FORM, SOURCE_ACCOUNT_SETTINGS, evidence);
    }

    @Override
    public Optional<PreferenceKey> unsubscribeTopic(String token) {
        return tokens.verify(token).map(UnsubscribeTokens.Parsed::topic);
    }

    @Override
    public Optional<PreferenceKey> unsubscribe(String token, Evidence evidence) {
        Optional<UnsubscribeTokens.Parsed> parsed = tokens.verify(token);
        if (parsed.isEmpty()) {
            return Optional.empty();
        }
        long userId = parsed.get().userId();
        PreferenceKey topic = parsed.get().topic();
        // 账号已注销：抑制名单与同意证据此前已留下，这里不再写任何数据，令牌照常返回成功
        if (recipients.resolve(userId).isPresent()) {
            String source = MarketingConsentGateway.SOURCE_UNSUBSCRIBE_LINK;
            change(userId, topic, false, source, source, evidence);
        }
        return Optional.of(topic);
    }

    @Override
    public void suppress(String channel, String address, Reason reason) {
        MessageChannel ch = NotificationSendService.channelOf(channel);
        suppression.addAllScope(ch.name(), NotificationSendService.addressHash(ch, address), reason.name(), now());
    }

    private void change(
            long userId, PreferenceKey key, boolean optedIn, String gatewaySource, String source, Evidence evidence) {
        if (!key.consentBased()) {
            preferences.upsert(BUYER, userId, key.category(), key.channel(), optedIn, source, "", now());
            return;
        }
        if (!optedIn) {
            applyConsent(userId, key, false, true, source, CONSENT_TEXT_VERSION, now());
        }
        consents.record(new MarketingConsentGateway.ConsentWrite(
                userId, key.channel(), optedIn, gatewaySource, CONSENT_TEXT_VERSION, evidence));
        if (optedIn) {
            applyConsent(userId, key, true, false, source, CONSENT_TEXT_VERSION, now());
        }
    }

    /**
     * 写同意副本并按写入后的最终状态联动抑制名单（事件可能乱序：较旧的事件不改变副本，也就不会误删较新的退订）。
     *
     * @param withdrawn 是撤回（注册时未勾选的 DENIED 不算，不写抑制名单）
     */
    void applyConsent(
            long userId,
            PreferenceKey key,
            boolean optedIn,
            boolean withdrawn,
            String source,
            String textVersion,
            LocalDateTime at) {
        preferences.upsert(BUYER, userId, key.category(), key.channel(), optedIn, source, textVersion, at);
        if (key != PreferenceKey.MARKETING_EMAIL) {
            return;
        }
        Optional<RecipientResolver.Recipient> to = recipients.resolve(userId);
        if (to.isEmpty() || to.get().email() == null) {
            return;
        }
        PreferenceRow row = preferences.find(BUYER, userId, key.category(), key.channel());
        String hash = NotificationSendService.addressHash(
                MessageChannel.EMAIL, to.get().email());
        if (row != null && Boolean.TRUE.equals(row.optedIn)) {
            suppression.removeUnsubscribe(MessageChannel.EMAIL.name(), hash);
        } else if (withdrawn) {
            suppression.addUnsubscribe(MessageChannel.EMAIL.name(), hash, now());
        }
    }

    private PreferenceRow rowOrCopy(long userId, PreferenceKey key) {
        PreferenceRow row = preferences.find(BUYER, userId, key.category(), key.channel());
        if (row != null || !key.consentBased()) {
            return row;
        }
        Optional<Boolean> source = consents.current(userId, key.channel());
        if (source.isEmpty()) {
            return null;
        }
        preferences.upsert(BUYER, userId, key.category(), key.channel(), source.get(), "CONSENT_STATE", "", now());
        return preferences.find(BUYER, userId, key.category(), key.channel());
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
