package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.BuyerPasswordApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.BuyerPasswordRules;
import com.yuanyuan.user.infrastructure.BuyerPasswordStore;
import com.yuanyuan.user.infrastructure.PasswordHasher;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 手机号注册与密码登录（中国站，cn-#97）。注册、找回密码各用自己的验证码用途，登录码不能拿来注册或改密码。
 *
 * <p>方法都不开外层事务：验证码的失败计次必须落库，不能随异常回滚；Argon2 比对要上百毫秒，也不占着数据库事务。
 */
@Service
class BuyerPasswordService implements BuyerPasswordApi {

    static final String PURPOSE_REGISTER = "REGISTER";
    static final String PURPOSE_RESET = "RESET_PASSWORD";

    static final Duration WINDOW = Duration.ofMinutes(15);
    static final int MAX_FAILURES_PER_ACCOUNT = 10;
    /** 同一手机号窗口内错满这么多次后，每次再试都要先过人机验证（站点启用时，cn-#98）。 */
    static final int CHALLENGE_AFTER_FAILURES = 5;

    static final int MAX_FAILURES_PER_IP = 50;
    private static final String BUYER = "BUYER";

    private final OtpService otp;
    private final UserAccounts accounts;
    private final BuyerPasswordStore store;
    private final PasswordHasher hasher;
    private final RedisRateLimiter limiter;
    private final LoginSessions sessions;
    private final RiskGate risk;
    private final PhonePrecheck precheck;
    private final LoginMethods loginMethods;
    private final Clock clock;

    BuyerPasswordService(
            OtpService otp,
            UserAccounts accounts,
            BuyerPasswordStore store,
            PasswordHasher hasher,
            RedisRateLimiter limiter,
            LoginSessions sessions,
            RiskGate risk,
            PhonePrecheck precheck,
            LoginMethods loginMethods,
            Clock clock) {
        this.otp = otp;
        this.accounts = accounts;
        this.store = store;
        this.hasher = hasher;
        this.limiter = limiter;
        this.sessions = sessions;
        this.risk = risk;
        this.precheck = precheck;
        this.loginMethods = loginMethods;
        this.clock = clock;
    }

    // ---------- 注册 ----------

    @Override
    public AuthApi.SendOtpResult sendRegisterOtp(AuthApi.SendPhoneOtpCommand cmd) {
        loginMethods.require(LoginMethods.PASSWORD);
        String phone = AuthService.requirePhone(cmd.phone());
        // 先过人机验证再查手机号是否注册：防刷短信，也防批量试探号码（cn-#98）；限次内提前告知（cn-#155）
        precheck.run(cmd.challengeToken(), cmd.ip(), () -> requireCanRegister(phone));
        boolean human = risk.requireHuman(cmd.challengeToken(), cmd.ip());
        requireCanRegister(phone);
        return sent(otp.sendSms(phone, PURPOSE_REGISTER, cmd.ip(), cmd.deviceId(), 0, cmd.challengeToken(), human));
    }

    @Override
    public AuthApi.BuyerLoginResult register(AuthApi.VerifyPhoneOtpCommand cmd) {
        loginMethods.require(LoginMethods.PASSWORD);
        String phone = AuthService.requirePhone(cmd.phone());
        // 注册同意与注册风控在消耗验证码之前判定：没勾选或被拦时验证码仍可再用
        loginMethods.requireSignUpAgreement(cmd.agreementAccepted());
        requireCanRegister(phone);
        String target = OtpService.phoneHash(phone);
        risk.require(
                new RiskApi.RiskAssessRequest(
                        "signup-phone-" + cmd.challengeId() + "-" + Hashes.randomToken(8),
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
        otp.verifySms(cmd.challengeId(), phone, PURPOSE_REGISTER, cmd.code());
        UserRow u = accounts.registerByPhone(
                phone,
                UserAccounts.SOURCE_SMS,
                cmd.termsVersion(),
                cmd.privacyVersion(),
                cmd.ip(),
                cmd.userAgent(),
                AuthService.agreement(cmd.agreementAccepted(), cmd.channel()));
        return new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), true);
    }

    // ---------- 密码登录 ----------

    @Override
    public AuthApi.BuyerLoginResult login(PasswordLoginCommand cmd) {
        loginMethods.require(LoginMethods.PASSWORD);
        String phone = AuthService.requirePhone(cmd.phone());
        // 先占用一次尝试再比对（并发请求不能绕过上限），成功后清零；按手机号哈希计，与是否注册无关
        String accountKey = "auth:pwd:fail:" + OtpService.phoneHash(phone);
        if (failures(accountKey) >= CHALLENGE_AFTER_FAILURES) {
            // 没过人机验证的不占尝试次数
            risk.requireHuman(cmd.challengeToken(), cmd.ip());
        }
        if (!limiter.withinLimit(accountKey, MAX_FAILURES_PER_ACCOUNT, WINDOW)) {
            throw new BizException(UserError.AUTH_PASSWORD_LOCKED);
        }
        String ipKey = cmd.ip() == null ? null : "auth:pwd:fail-ip:" + cmd.ip();
        if (ipKey != null && failures(ipKey) >= MAX_FAILURES_PER_IP) {
            throw new BizException(CommonError.COMMON_RATE_LIMITED);
        }
        UserRow u = accounts.findByPhone(phone);
        String hash = u == null ? null : store.hashOf(u.id).orElse(null);
        // 没有账号或没设密码时也做一次比对，不按响应时间暴露手机号是否注册
        boolean matches = hasher.matches(attempt(cmd.password()), hash);
        if (hash == null || !matches) {
            if (ipKey != null) {
                limiter.withinLimit(ipKey, MAX_FAILURES_PER_IP, WINDOW);
            }
            throw new BizException(UserError.AUTH_PHONE_LOGIN_FAILED);
        }
        accounts.ensureCanLogin(u);
        if (!store.touchLogin(u.id, hash, u.status, now())) {
            throw new BizException(UserError.AUTH_PHONE_LOGIN_FAILED);
        }
        limiter.reset(accountKey);
        return new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), false);
    }

    // ---------- 忘记密码 ----------

    @Override
    public AuthApi.SendOtpResult sendResetOtp(AuthApi.SendPhoneOtpCommand cmd) {
        loginMethods.require(LoginMethods.PASSWORD);
        String phone = AuthService.requirePhone(cmd.phone());
        precheck.run(cmd.challengeToken(), cmd.ip(), () -> requireRegistered(phone));
        boolean human = risk.requireHuman(cmd.challengeToken(), cmd.ip());
        UserRow u = requireRegistered(phone);
        accounts.ensureCanLogin(u);
        return sent(otp.sendSms(phone, PURPOSE_RESET, cmd.ip(), cmd.deviceId(), u.id, cmd.challengeToken(), human));
    }

    @Override
    public AuthApi.BuyerLoginResult reset(ResetPasswordCommand cmd) {
        loginMethods.require(LoginMethods.PASSWORD);
        String phone = AuthService.requirePhone(cmd.phone());
        requireStrong(cmd.newPassword(), phone);
        otp.verifySms(cmd.challengeId(), phone, PURPOSE_RESET, cmd.code());
        UserRow u = requireRegistered(phone);
        accounts.ensureCanLogin(u);
        replace(u, store.hashOf(u.id).orElse(null), cmd.newPassword());
        sessions.revokeOthers(BUYER, u.id, cmd.keepAuthSessionId());
        limiter.reset("auth:pwd:fail:" + OtpService.phoneHash(phone));
        limiter.reset(changeKey(u.id));
        return new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), false);
    }

    // ---------- 已登录：设置与修改 ----------

    @Override
    public PasswordStatus status(long userId) {
        UserRow u = accounts.get(userId);
        boolean available = loginMethods.isEnabled(LoginMethods.PASSWORD) && u != null && u.phone != null;
        return new PasswordStatus(available, available && store.hashOf(userId).isPresent());
    }

    @Override
    public void setPassword(SetPasswordCommand cmd) {
        loginMethods.require(LoginMethods.PASSWORD);
        UserRow u = accounts.get(cmd.userId());
        if (u == null || u.phone == null) {
            // 密码只配合手机号登录；没有手机号的账号设了也用不上
            throw new BizException(UserError.AUTH_LOGIN_METHOD_DISABLED);
        }
        accounts.ensureCanLogin(u);
        String current = store.hashOf(u.id).orElse(null);
        if (current == null) {
            if (!cmd.recentlyAuthenticated()) {
                throw new BizException(UserError.AUTH_REAUTH_REQUIRED);
            }
            requireStrong(cmd.newPassword(), u.phone);
        } else {
            requireStrong(cmd.newPassword(), u.phone);
            if (!limiter.withinLimit(changeKey(u.id), MAX_FAILURES_PER_ACCOUNT, WINDOW)) {
                throw new BizException(CommonError.COMMON_RATE_LIMITED);
            }
            if (!hasher.matches(attempt(cmd.currentPassword()), current)) {
                throw new BizException(UserError.AUTH_PASSWORD_INCORRECT);
            }
            limiter.reset(changeKey(u.id));
        }
        replace(u, current, cmd.newPassword());
        sessions.revokeOthers(BUYER, u.id, cmd.keepAuthSessionId());
    }

    private void replace(UserRow u, String expectedHash, String newPassword) {
        if (!store.replace(u.id, expectedHash, u.status, hasher.hash(newPassword), now())) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
    }

    private void requireCanRegister(String phone) {
        if (accounts.findByPhone(phone) != null) {
            throw new BizException(UserError.AUTH_PHONE_REGISTERED);
        }
        accounts.requireSignUpOpen(phone);
    }

    private UserRow requireRegistered(String phone) {
        UserRow u = accounts.findByPhone(phone);
        if (u == null) {
            throw new BizException(UserError.AUTH_PHONE_NOT_REGISTERED);
        }
        return u;
    }

    static void requireStrong(String password, String phone) {
        BuyerPasswordRules.check(password, phone).ifPresent(p -> {
            throw new BizException(
                    UserError.AUTH_PASSWORD_RULES,
                    MessageText.variant(UserError.AUTH_PASSWORD_RULES, p.variant()),
                    Map.of("field", "newPassword"));
        });
    }

    /** 超长输入不可能是对的密码：按空串比对，不为它多花哈希时间。 */
    private static String attempt(String password) {
        return password == null || password.length() > BuyerPasswordRules.MAX ? "" : password;
    }

    private int failures(String key) {
        String v = limiter.redis().opsForValue().get(key);
        return v == null ? 0 : Integer.parseInt(v);
    }

    private static String changeKey(long userId) {
        return "auth:pwd:change:" + userId;
    }

    private static AuthApi.SendOtpResult sent(long challengeId) {
        return new AuthApi.SendOtpResult(challengeId, (int) OtpService.COOLDOWN.toSeconds());
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
