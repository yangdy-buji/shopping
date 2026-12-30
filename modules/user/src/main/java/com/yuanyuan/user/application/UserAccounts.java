package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.user.ConsentChanged;
import com.yuanyuan.events.user.UserRegistered;
import com.yuanyuan.user.api.ConsentPurpose;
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
import com.yuanyuan.user.infrastructure.UserWechatOpenidMapper;
import com.yuanyuan.user.infrastructure.UserWechatOpenidRow;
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
    private final UserWechatOpenidMapper openids;
    private final ConsentRecordMapper consentRecords;
    private final ConsentStateMapper consentStates;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final InviteOnlyGate inviteOnly;

    UserAccounts(
            UserMapper users,
            UserIdentityMapper identities,
            UserWechatOpenidMapper openids,
            ConsentRecordMapper consentRecords,
            ConsentStateMapper consentStates,
            ApplicationEventPublisher events,
            Clock clock,
            InviteOnlyGate inviteOnly) {
        this.inviteOnly = inviteOnly;
        this.users = users;
        this.identities = identities;
        this.openids = openids;
        this.consentRecords = consentRecords;
        this.consentStates = consentStates;
        this.events = events;
        this.clock = clock;
    }

    /** 手机号验证码注册的来源（user.register_source）。 */
    static final String SOURCE_SMS = "SMS";

    /** 微信登录首次绑定手机号注册的来源（中国站 cn-#28）。 */
    static final String SOURCE_WECHAT = "WECHAT";

    /** 一次性命令新建的测试账号（中国站 cn-#157）。 */
    static final String SOURCE_TEST = "TEST";

    /** 支付宝登录首次绑定手机号注册的来源（中国站 cn-#122）。 */
    static final String SOURCE_ALIPAY = "ALIPAY";

    /** user_identity.provider：支付宝用户标识（open_id 或 user_id）。 */
    static final String PROVIDER_ALIPAY = "ALIPAY";

    /** user_identity.provider：微信 unionid。 */
    static final String PROVIDER_WECHAT = "WECHAT";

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

    /** 邀约内测时没受邀的不能新建账号（cn-#108）：发码与消耗验证码之前先问一次，建账号时再兜底一次。邮箱注册传 null。 */
    void requireSignUpOpen(String e164) {
        inviteOnly.requireSignUp(e164);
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
        requireSignUpOpen(null);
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
        return registerByPhone(e164, SOURCE_SMS, termsVersion, privacyVersion, ip, userAgent);
    }

    /** @param source {@link #SOURCE_SMS} 或 {@link #SOURCE_WECHAT}（微信登录绑定手机号时注册） */
    @Transactional
    public UserRow registerByPhone(
            String e164, String source, String termsVersion, String privacyVersion, String ip, String userAgent) {
        return registerByPhone(e164, source, termsVersion, privacyVersion, ip, userAgent, null);
    }

    /**
     * 注册时买家勾选的同意（中国站 cn-#63）。
     *
     * @param ageConfirmed 确认已年满十四周岁（与同意用户协议、隐私政策同一个勾选）
     * @param channel 请求端（web / h5 / miniprogram / app）
     */
    public record SignUpAgreement(boolean ageConfirmed, String channel) {}

    /**
     * @param agreement 买家勾选的注册同意；为空表示站点不要求勾选（美国站“继续即同意”）。有勾选时条款与隐私政策同意记录带渠道，另记一条
     *     {@code MINIMUM_AGE}（已年满十四周岁）证据
     */
    @Transactional
    public UserRow registerByPhone(
            String e164,
            String source,
            String termsVersion,
            String privacyVersion,
            String ip,
            String userAgent,
            SignUpAgreement agreement) {
        requireSignUpOpen(e164);
        LocalDateTime now = now();
        UserRow u = new UserRow();
        u.phone = e164;
        u.emailVerified = false;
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
        String channel = agreement == null ? null : agreement.channel();
        consent(sid, "TERMS", "GRANTED", termsVersion, ip, userAgent, now, channel);
        consent(sid, "PRIVACY_POLICY", "GRANTED", privacyVersion, ip, userAgent, now, channel);
        consent(sid, "MARKETING_SMS", "DENIED", privacyVersion, ip, userAgent, now, channel);
        if (agreement != null && agreement.ageConfirmed()) {
            // 年满十四周岁的确认只留证据，不是可撤回的同意（不进 consent_state、不发事件）
            ConsentRecordRow r =
                    consentRow(sid, ConsentPurpose.MINIMUM_AGE.name(), "GRANTED", privacyVersion, ip, userAgent, now);
            r.channel = channel;
            consentRecords.insert(r);
        }
        events.publishEvent(new UserRegistered(
                DomainEvent.newEventId(), "U" + u.id, clock.instant(), u.id, source, false, BizCoded.NONE));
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
        if (PROVIDER_WECHAT.equals(provider)) {
            // 解绑微信要连各端 openid 一起删，否则按 openid 仍能登录（cn-#28）
            int n = openids.delete(new QueryWrapper<UserWechatOpenidRow>().eq("user_id", userId));
            return n
                    + identities.delete(new QueryWrapper<UserIdentityRow>()
                            .eq("user_id", userId)
                            .eq("provider", provider));
        }
        return identities.delete(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<UserIdentityRow>()
                .eq("user_id", userId)
                .eq("provider", provider));
    }

    /** 绑定了该第三方身份的用户；没有为 null。 */
    Long userByIdentity(String provider, String subject) {
        UserIdentityRow row = identities.selectOne(
                new QueryWrapper<UserIdentityRow>().eq("provider", provider).eq("provider_subject", subject));
        return row == null ? null : row.userId;
    }

    /** 该用户在某提供方上的绑定；没有为 null。 */
    UserIdentityRow identityOf(long userId, String provider) {
        return identities.selectOne(
                new QueryWrapper<UserIdentityRow>().eq("user_id", userId).eq("provider", provider));
    }

    /** 微信某端 openid 对应的用户；没有为 null（cn-#28）。 */
    Long userByOpenid(String appId, String openid) {
        UserWechatOpenidRow row = openids.selectOne(
                new QueryWrapper<UserWechatOpenidRow>().eq("app_id", appId).eq("openid", openid));
        return row == null ? null : row.userId;
    }

    /** 用户在微信某端（AppID）的 openid；没有为 null（cn-#31）。 */
    String openidOf(long userId, String appId) {
        // 没有 unionid 时同一账号可能绑过多个微信，取最近绑定的
        return openids
                .selectList(new QueryWrapper<UserWechatOpenidRow>()
                        .eq("user_id", userId)
                        .eq("app_id", appId)
                        .orderByDesc("created_at", "id"))
                .stream()
                .findFirst()
                .map(row -> row.openid)
                .orElse(null);
    }

    /** 记下微信某端 openid；已记过（同一用户）跳过，被别的用户占用时抛冲突。 */
    void linkOpenid(long userId, String app, String appId, String openid) {
        Long owner = userByOpenid(appId, openid);
        if (owner != null) {
            if (owner != userId) {
                throw new BizException(UserError.AUTH_WECHAT_ALREADY_BOUND);
            }
            return;
        }
        UserWechatOpenidRow row = new UserWechatOpenidRow();
        row.userId = userId;
        row.app = app;
        row.appId = appId;
        row.openid = openid;
        row.createdAt = now();
        row.updatedAt = row.createdAt;
        openids.insert(row);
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
        consent(subjectId, purpose, status, version, ip, ua, now, null);
    }

    private static ConsentRecordRow consentRow(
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
        return r;
    }

    private void consent(
            String subjectId,
            String purpose,
            String status,
            String version,
            String ip,
            String ua,
            LocalDateTime now,
            String channel) {
        ConsentRecordRow r = consentRow(subjectId, purpose, status, version, ip, ua, now);
        r.channel = channel;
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
