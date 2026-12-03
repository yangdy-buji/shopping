package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.user.ConsentChanged;
import com.yuanyuan.events.user.UserRegistered;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.domain.PhoneNumbers;
import com.yuanyuan.user.infrastructure.ConsentRecordMapper;
import com.yuanyuan.user.infrastructure.ConsentRecordRow;
import com.yuanyuan.user.infrastructure.ConsentStateMapper;
import com.yuanyuan.user.infrastructure.UserIdentityMapper;
import com.yuanyuan.user.infrastructure.UserIdentityRow;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 买家账号的查找、注册与登录状态更新（注册时记录条款与隐私政策同意，营销邮件默认不勾选）。 */
@Component
class UserAccounts {

    private final UserMapper users;
    private final UserIdentityMapper identities;
    private final ConsentRecordMapper consentRecords;
    private final ConsentStateMapper consentStates;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    UserAccounts(
            UserMapper users,
            UserIdentityMapper identities,
            ConsentRecordMapper consentRecords,
            ConsentStateMapper consentStates,
            ApplicationEventPublisher events,
            Clock clock) {
        this.users = users;
        this.identities = identities;
        this.consentRecords = consentRecords;
        this.consentStates = consentStates;
        this.events = events;
        this.clock = clock;
    }

    /** 手机号验证码注册的来源（user.register_source）。 */
    static final String SOURCE_SMS = "SMS";

    UserRow findByEmail(String normalizedEmail) {
        return users.selectOne(new QueryWrapper<UserRow>().eq("email", normalizedEmail));
    }

    UserRow findByPhone(String e164) {
        return users.selectOne(new QueryWrapper<UserRow>().eq("phone", e164));
    }

    UserRow get(long userId) {
        return users.selectById(userId);
    }

    void ensureCanLogin(UserRow u) {
        if (!BuyerStatus.canSignIn(u.status)) {
            throw new BizException(UserError.AUTH_ACCOUNT_UNAVAILABLE);
        }
    }

    @Transactional
    public UserRow register(
            String normalizedEmail,
            boolean emailVerified,
            String source,
            String termsVersion,
            String privacyVersion,
            boolean marketingOptIn,
            String ip,
            String userAgent) {
        LocalDateTime now = now();
        UserRow u = new UserRow();
        u.email = normalizedEmail;
        u.emailVerified = emailVerified;
        u.accountStatus = "ACTIVE";
        u.status = BuyerStatus.NORMAL.name();
        u.registerSource = source;
        u.termsVersion = termsVersion;
        u.privacyVersion = privacyVersion;
        u.termsAcceptedAt = now;
        u.lastLoginAt = now;
        u.version = 0;
        u.createdAt = now;
        u.updatedAt = now;
        users.insert(u);
        String sid = String.valueOf(u.id);
        consent(sid, "TERMS", "GRANTED", termsVersion, ip, userAgent, now);
        consent(sid, "PRIVACY_POLICY", "GRANTED", privacyVersion, ip, userAgent, now);
        consent(sid, "MARKETING_EMAIL", marketingOptIn ? "GRANTED" : "DENIED", privacyVersion, ip, userAgent, now);
        events.publishEvent(new UserRegistered(
                DomainEvent.newEventId(), "U" + u.id, clock.instant(), u.id, source, marketingOptIn, BizCoded.NONE));
        return u;
    }

    /**
     * 手机号验证码注册（中国站 cn-#27）：账号只有手机号、没有邮箱；记录条款与隐私政策同意，营销短信记为未同意（营销短信的同意入口随 C4）。
     */
    @Transactional
    public UserRow registerByPhone(
            String e164, String termsVersion, String privacyVersion, String ip, String userAgent) {
        LocalDateTime now = now();
        UserRow u = new UserRow();
        u.phone = e164;
        u.emailVerified = false;
        u.accountStatus = "ACTIVE";
        u.status = BuyerStatus.NORMAL.name();
        u.registerSource = SOURCE_SMS;
        u.termsVersion = termsVersion;
        u.privacyVersion = privacyVersion;
        u.termsAcceptedAt = now;
        u.lastLoginAt = now;
        u.version = 0;
        u.createdAt = now;
        u.updatedAt = now;
        users.insert(u);
        String sid = String.valueOf(u.id);
        consent(sid, "TERMS", "GRANTED", termsVersion, ip, userAgent, now);
        consent(sid, "PRIVACY_POLICY", "GRANTED", privacyVersion, ip, userAgent, now);
        consent(sid, "MARKETING_SMS", "DENIED", privacyVersion, ip, userAgent, now);
        events.publishEvent(new UserRegistered(
                DomainEvent.newEventId(), "U" + u.id, clock.instant(), u.id, SOURCE_SMS, false, BizCoded.NONE));
        return u;
    }

    /** 社交账号首次登录：注册与绑定同一事务。 */
    @Transactional
    public UserRow registerSocial(
            String normalizedEmail,
            boolean emailVerified,
            String provider,
            String subject,
            String termsVersion,
            String privacyVersion,
            String ip,
            String userAgent) {
        UserRow u =
                register(normalizedEmail, emailVerified, provider, termsVersion, privacyVersion, false, ip, userAgent);
        bindIdentity(u.id, provider, subject);
        return u;
    }

    java.util.List<UserIdentityRow> identities(long userId) {
        return identities.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<UserIdentityRow>()
                .eq("user_id", userId)
                .orderByAsc("created_at"));
    }

    int unbindIdentity(long userId, String provider) {
        return identities.delete(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<UserIdentityRow>()
                .eq("user_id", userId)
                .eq("provider", provider));
    }

    public void bindIdentity(long userId, String provider, String subject) {
        UserIdentityRow row = new UserIdentityRow();
        row.userId = userId;
        row.provider = provider;
        row.providerSubject = subject;
        row.createdAt = now();
        identities.insert(row);
    }

    void markLogin(UserRow u, boolean emailVerified) {
        u.lastLoginAt = now();
        u.updatedAt = u.lastLoginAt;
        if (emailVerified) {
            u.emailVerified = true;
        }
        users.updateById(u);
    }

    private void consent(
            String subjectId, String purpose, String status, String version, String ip, String ua, LocalDateTime now) {
        ConsentRecordRow r = new ConsentRecordRow();
        r.subjectType = "USER";
        r.subjectId = subjectId;
        r.purpose = purpose;
        r.status = status;
        r.source = "SIGN_UP";
        r.textVersion = version == null ? "unknown" : version;
        r.ip = ip;
        r.userAgent = ua == null ? null : ua.substring(0, Math.min(ua.length(), 512));
        r.createdAt = now;
        consentRecords.insert(r);
        consentStates.upsert("USER", subjectId, purpose, status, r.textVersion, now);
        // 注册不经 ConsentService，这里同样发布（通知模块的营销同意副本；变更 iteration-5 #151）
        events.publishEvent(new ConsentChanged(
                DomainEvent.newEventId(),
                "USER:" + subjectId,
                clock.instant(),
                "USER",
                subjectId,
                purpose,
                status,
                r.source,
                r.textVersion,
                BizCoded.NONE));
    }

    static String displayName(UserRow u) {
        if (u.nickname != null && !u.nickname.isBlank()) {
            return u.nickname;
        }
        if (u.email == null) {
            // 只有手机号的账号（cn-#27）显示掩码手机号，如 138****8000
            return u.phone == null ? "Customer" : PhoneNumbers.mask(u.phone);
        }
        return u.email.substring(0, u.email.indexOf('@'));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
