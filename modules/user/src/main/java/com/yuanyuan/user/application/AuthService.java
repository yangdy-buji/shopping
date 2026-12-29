package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.EmailAddresses;
import com.yuanyuan.user.domain.PhoneNumbers;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserIdentityMapper;
import com.yuanyuan.user.infrastructure.UserIdentityRow;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuthService implements AuthApi {

    static final String PURPOSE_LOGIN = "LOGIN";
    static final String PURPOSE_SOCIAL_BIND = "SOCIAL_BIND";
    private static final Duration BIND_TTL = Duration.ofMinutes(10);

    private final OtpService otp;
    private final UserAccounts accounts;
    private final UserIdentityMapper identities;
    private final LoginSessions sessions;
    private final AdminCredentials admins;
    private final BreakGlassPolicy breakGlass;
    private final RedisRateLimiter limiter;
    private final NotificationSendApi notifications;
    private final RiskGate risk;
    private final PhonePrecheck precheck;
    private final LoginMethods loginMethods;
    private final Clock clock;

    AuthService(
            OtpService otp,
            UserAccounts accounts,
            UserIdentityMapper identities,
            LoginSessions sessions,
            AdminCredentials admins,
            BreakGlassPolicy breakGlass,
            RedisRateLimiter limiter,
            NotificationSendApi notifications,
            RiskGate risk,
            PhonePrecheck precheck,
            LoginMethods loginMethods,
            Clock clock) {
        this.otp = otp;
        this.accounts = accounts;
        this.identities = identities;
        this.sessions = sessions;
        this.admins = admins;
        this.breakGlass = breakGlass;
        this.limiter = limiter;
        this.notifications = notifications;
        this.risk = risk;
        this.precheck = precheck;
        this.loginMethods = loginMethods;
        this.clock = clock;
    }

    // ---------- 邮箱验证码 ----------

    @Override
    public SendOtpResult sendOtp(SendOtpCommand cmd) {
        loginMethods.require(LoginMethods.EMAIL_OTP);
        String email = requireEmail(cmd.email());
        UserRow existing = accounts.findByEmail(email);
        if (existing == null) {
            accounts.requireSignUpOpen(null);
        }
        long id = otp.send(
                email,
                PURPOSE_LOGIN,
                cmd.ip(),
                cmd.deviceId(),
                existing == null ? 0 : existing.id,
                cmd.challengeToken());
        return new SendOtpResult(id, (int) OtpService.COOLDOWN.toSeconds());
    }

    /** 不在外层事务中：校验失败的计次必须落库，不能随异常回滚。注册在 UserAccounts 内单独成事务。 */
    @Override
    public BuyerLoginResult verifyOtp(VerifyOtpCommand cmd) {
        loginMethods.require(LoginMethods.EMAIL_OTP);
        String email = requireEmail(cmd.email());
        UserRow u = accounts.findByEmail(email);
        if (u == null) {
            accounts.requireSignUpOpen(null);
            // 注册风控在消费验证码之前判定，被拦时验证码仍可用（解除拦截后同一个码可继续注册）；
            // 每次尝试独立 requestId（同一挑战复用会让首次 BLOCK 在解除后仍被幂等返回），校验次数本身受验证码 5 次上限约束
            risk.require(
                    signUp("signup-otp-" + cmd.challengeId() + "-" + Hashes.randomToken(8), email, cmd.ip()),
                    cmd.challengeToken());
        }
        otp.verify(cmd.challengeId(), email, PURPOSE_LOGIN, cmd.code());
        u = accounts.findByEmail(email);
        if (u == null) {
            u = accounts.register(
                    email,
                    true,
                    "OTP",
                    cmd.termsVersion(),
                    cmd.privacyVersion(),
                    cmd.marketingEmailOptIn(),
                    cmd.ip(),
                    cmd.userAgent());
            return new BuyerLoginResult(u.id, UserAccounts.displayName(u), true);
        }
        accounts.ensureCanLogin(u);
        accounts.markLogin(u, true);
        return new BuyerLoginResult(u.id, UserAccounts.displayName(u), false);
    }

    // ---------- 手机号验证码（中国站 cn-#12、cn-#27） ----------

    @Override
    public List<String> loginMethods() {
        return loginMethods.enabled();
    }

    @Override
    public SendOtpResult sendPhoneOtp(SendPhoneOtpCommand cmd) {
        loginMethods.require(LoginMethods.PHONE_OTP);
        String phone = requirePhone(cmd.phone());
        // 先过人机验证再查手机号是否注册：防刷短信，也防批量试探号码（cn-#98）；限次内提前告知（cn-#155）
        precheck.run(cmd.challengeToken(), cmd.ip(), () -> requireCanUse(phone, cmd.wechatBind()));
        boolean human = risk.requireHuman(cmd.challengeToken(), cmd.ip());
        UserRow existing = requireCanUse(phone, cmd.wechatBind());
        long id = otp.sendSms(
                phone,
                PURPOSE_LOGIN,
                cmd.ip(),
                cmd.deviceId(),
                existing == null ? 0 : existing.id,
                cmd.challengeToken(),
                human);
        return new SendOtpResult(id, (int) OtpService.COOLDOWN.toSeconds());
    }

    /** 同邮箱验证码：不在外层事务中（校验失败的计次必须落库）；注册风控在消费验证码之前判定。 */
    @Override
    public BuyerLoginResult verifyPhoneOtp(VerifyPhoneOtpCommand cmd) {
        loginMethods.require(LoginMethods.PHONE_OTP);
        String phone = requirePhone(cmd.phone());
        UserRow u = accounts.findByPhone(phone);
        if (u == null) {
            requireSignUpBySms();
            accounts.requireSignUpOpen(phone);
            // 将新建账号：站点要求的注册同意在消耗验证码之前校验（cn-#63），没勾选的不建账号、验证码仍可再用
            loginMethods.requireSignUpAgreement(cmd.agreementAccepted());
            String target = OtpService.phoneHash(phone);
            risk.require(
                    new RiskApi.RiskAssessRequest(
                            "signup-sms-" + cmd.challengeId() + "-" + Hashes.randomToken(8),
                            RiskApi.RiskScene.SIGN_UP,
                            "VISITOR",
                            target,
                            null,
                            null,
                            cmd.ip(),
                            null,
                            null,
                            Map.of("phoneHash", target)),
                    cmd.challengeToken());
        }
        otp.verifySms(cmd.challengeId(), phone, PURPOSE_LOGIN, cmd.code());
        u = accounts.findByPhone(phone);
        if (u == null) {
            loginMethods.requireSignUpAgreement(cmd.agreementAccepted());
            u = accounts.registerByPhone(
                    phone,
                    UserAccounts.SOURCE_SMS,
                    cmd.termsVersion(),
                    cmd.privacyVersion(),
                    cmd.ip(),
                    cmd.userAgent(),
                    agreement(cmd.agreementAccepted(), cmd.channel()));
            return new BuyerLoginResult(u.id, UserAccounts.displayName(u), true);
        }
        accounts.ensureCanLogin(u);
        accounts.markLogin(u, false);
        return new BuyerLoginResult(u.id, UserAccounts.displayName(u), false);
    }

    /** 注册与登录分开的站点（开放密码登录，cn-#97）：没注册的手机号走注册流程，登录短信不发、登录码也不建账号。 */
    /** 手机号对应的账号；没有账号时本站须允许这样新建，否则拒绝。 */
    private UserRow requireCanUse(String phone, boolean wechatBind) {
        UserRow existing = accounts.findByPhone(phone);
        if (existing == null) {
            if (!wechatBind) {
                requireSignUpBySms();
            }
            accounts.requireSignUpOpen(phone);
        }
        return existing;
    }

    private void requireSignUpBySms() {
        if (loginMethods.isEnabled(LoginMethods.PASSWORD)) {
            throw new BizException(UserError.AUTH_PHONE_NOT_REGISTERED);
        }
    }

    /** 勾选了注册同意时的证据（cn-#63）；没勾选（站点不要求）为空。 */
    static UserAccounts.SignUpAgreement agreement(Boolean accepted, String channel) {
        return Boolean.TRUE.equals(accepted) ? new UserAccounts.SignUpAgreement(true, channel) : null;
    }

    private static RiskApi.RiskAssessRequest signUp(String requestId, String email, String ip) {
        return new RiskApi.RiskAssessRequest(
                requestId,
                RiskApi.RiskScene.SIGN_UP,
                "VISITOR",
                Hashes.emailHash(email),
                email,
                null,
                ip,
                null,
                null,
                Map.of());
    }

    // ---------- Google / Apple ----------

    @Override
    public SocialLoginResult socialLogin(SocialLoginCommand cmd) {
        loginMethods.require(cmd.provider() == null ? "" : cmd.provider().toLowerCase(java.util.Locale.ROOT));
        UserIdentityRow identity = identities.selectOne(new QueryWrapper<UserIdentityRow>()
                .eq("provider", cmd.provider())
                .eq("provider_subject", cmd.subject()));
        if (identity != null) {
            UserRow u = accounts.get(identity.userId);
            accounts.ensureCanLogin(u);
            accounts.markLogin(u, false);
            return loggedIn(new BuyerLoginResult(u.id, UserAccounts.displayName(u), false));
        }
        String email = EmailAddresses.normalize(cmd.email());
        if (email == null || !EmailAddresses.isValid(email)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "user.socialEmailMissing"));
        }
        UserRow existing = accounts.findByEmail(email);
        if (existing != null) {
            // 防账号接管：同邮箱账号须先用验证码证明邮箱所有权，再绑定社交账号
            accounts.ensureCanLogin(existing);
            long challengeId = otp.send(email, PURPOSE_SOCIAL_BIND, cmd.ip(), null, existing.id);
            String token = Hashes.randomToken();
            limiter.redis()
                    .opsForValue()
                    .set(bindKey(token), cmd.provider() + "|" + cmd.subject() + "|" + existing.id, BIND_TTL);
            return new SocialLoginResult("BIND_REQUIRED", null, challengeId, token, EmailAddresses.mask(email));
        }
        accounts.requireSignUpOpen(null);
        risk.require(signUp("signup-social-" + Hashes.randomToken(16), email, cmd.ip()));
        UserRow u = accounts.registerSocial(
                email,
                cmd.emailVerified(),
                cmd.provider(),
                cmd.subject(),
                cmd.termsVersion(),
                cmd.privacyVersion(),
                cmd.ip(),
                cmd.userAgent());
        return loggedIn(new BuyerLoginResult(u.id, UserAccounts.displayName(u), true));
    }

    @Override
    public java.util.List<SocialIdentityView> listSocialIdentities(long userId) {
        return accounts.identities(userId).stream()
                .map(r -> new SocialIdentityView(r.provider, r.createdAt.toInstant(java.time.ZoneOffset.UTC)))
                .toList();
    }

    @Override
    public void unbindSocial(long userId, String provider) {
        if (accounts.unbindIdentity(userId, provider) == 0) {
            return;
        }
        UserRow u = accounts.get(userId);
        if (u.email == null) {
            // 只有手机号的账号（中国站）没有邮箱可发提醒；短信安全提醒随 C4
            return;
        }
        notifications.sendNow(new NotificationSendApi.SendNowCommand(
                "social-unbound-" + userId + "-" + provider + "-" + clock.millis(),
                "AUTH_SOCIAL_UNBOUND",
                "EMAIL",
                "BUYER",
                userId,
                u.email,
                Map.of("provider", providerLabel(provider))));
    }

    /** 提醒邮件里的提供方名称。 */
    static String providerLabel(String provider) {
        return switch (provider == null ? "" : provider) {
            case "APPLE" -> "Apple";
            case "WECHAT" -> "WeChat";
            case "ALIPAY" -> "Alipay";
            default -> "Google";
        };
    }

    @Override
    public BuyerLoginResult confirmSocialBind(long challengeId, String code, String bindToken) {
        String v = bindToken == null ? null : limiter.redis().opsForValue().get(bindKey(bindToken));
        if (v == null) {
            throw new BizException(UserError.AUTH_SOCIAL_BIND_EXPIRED);
        }
        String[] parts = v.split("\\|");
        long userId = Long.parseLong(parts[2]);
        UserRow u = accounts.get(userId);
        accounts.ensureCanLogin(u);
        otp.verify(challengeId, u.email, PURPOSE_SOCIAL_BIND, code);
        limiter.redis().delete(bindKey(bindToken));
        accounts.bindIdentity(userId, parts[0], parts[1]);
        accounts.markLogin(u, true);
        String provider = providerLabel(parts[0]);
        notifications.sendNow(new NotificationSendApi.SendNowCommand(
                "social-bound-" + userId + "-" + parts[0],
                "AUTH_SOCIAL_BOUND",
                "EMAIL",
                "BUYER",
                userId,
                u.email,
                Map.of("provider", provider)));
        return new BuyerLoginResult(u.id, UserAccounts.displayName(u), false);
    }

    private static SocialLoginResult loggedIn(BuyerLoginResult r) {
        return new SocialLoginResult("LOGGED_IN", r, null, null, null);
    }

    private static String bindKey(String token) {
        return "auth:social-bind:" + Hashes.sha256Hex(token);
    }

    // ---------- 设备登录记录 ----------

    @Override
    public LoginRecord recordLogin(RecordLoginCommand cmd) {
        return sessions.record(cmd);
    }

    @Override
    public List<SessionView> listSessions(String accountType, long accountId, String currentSessionId) {
        return sessions.list(accountType, accountId, currentSessionId);
    }

    @Override
    public void revokeSession(String accountType, long accountId, long authSessionId) {
        sessions.revoke(accountType, accountId, authSessionId);
    }

    @Override
    public boolean revokeByToken(String token) {
        return sessions.revokeByToken(token);
    }

    @Override
    public void revokeAll(String accountType, long accountId) {
        sessions.revokeAll(accountType, accountId);
    }

    @Override
    public void revokeOtherSessions(String accountType, long accountId, long keepAuthSessionId) {
        sessions.revokeOthers(accountType, accountId, keepAuthSessionId);
    }

    @Override
    public java.util.Optional<String> refreshBuyerSession(long userId) {
        UserRow u = accounts.get(userId);
        if (u == null || !com.yuanyuan.user.domain.BuyerStatus.canSignIn(u.status)) {
            // 状态被封禁 / 注销（含绕过后台直接改库）后，下一次复核即吊销该买家全部会话（变更 iteration-5 #701）
            sessions.revokeAll("BUYER", userId);
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(UserAccounts.displayName(u));
    }

    // ---------- 员工 ----------

    @Override
    public AdminLoginResult adminLogin(AdminLoginCommand cmd) {
        return admins.login(cmd);
    }

    @Override
    public AdminLoginResult enrollAdminMfa(String enrollToken, String totp) {
        return admins.enroll(enrollToken, totp);
    }

    @Override
    public void changeAdminPassword(long accountId, String currentPassword, String newPassword) {
        admins.changePassword(accountId, currentPassword, newPassword);
    }

    @Override
    @Transactional
    public LoginRecord recordBreakGlassLogin(RecordLoginCommand cmd) {
        AdminAccountRow a = breakGlass.requireBreakGlass(cmd.accountType(), cmd.accountId());
        LoginRecord rec = sessions.record(cmd);
        breakGlass.recordLogin(a, rec.authSessionId(), cmd.ip());
        return rec;
    }

    static String requirePhone(String raw) {
        String phone = PhoneNumbers.normalize(raw, SiteContext.chinaSite());
        if (phone == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "user.phone"),
                    Map.of("field", "phone"));
        }
        return phone;
    }

    private static String requireEmail(String raw) {
        if (!EmailAddresses.isValid(raw)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "user.email"),
                    Map.of("field", "email"));
        }
        return EmailAddresses.normalize(raw);
    }
}
