package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.AlipayAuthApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.BuyerPasswordApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserIdentityRow;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Duration;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 支付宝登录与首次绑定手机号（中国站 cn-#122），见 {@link AlipayAuthApi}。
 *
 * <p>不开外层事务（同 {@link BuyerPasswordService}）：验证码与密码的失败计次必须落库，不能随异常回滚。注册成功而绑定失败时账号已在，
 * 买家再试一次会按手机号合并进去。
 */
@Service
class AlipayAuthService implements AlipayAuthApi {

    static final Duration BIND_TTL = Duration.ofMinutes(10);
    /** user_identity.provider_subject 的列长。 */
    private static final int MAX_SUBJECT = 128;

    private final UserAccounts accounts;
    private final OtpService otp;
    private final BuyerPasswordApi passwords;
    private final RiskGate risk;
    private final RedisRateLimiter limiter;
    private final LoginMethods loginMethods;

    AlipayAuthService(
            UserAccounts accounts,
            OtpService otp,
            BuyerPasswordApi passwords,
            RiskGate risk,
            RedisRateLimiter limiter,
            LoginMethods loginMethods) {
        this.accounts = accounts;
        this.otp = otp;
        this.passwords = passwords;
        this.risk = risk;
        this.limiter = limiter;
        this.loginMethods = loginMethods;
    }

    @Override
    public AlipayLoginResult login(String subject) {
        requireUsable(subject);
        Long userId = accounts.userByIdentity(UserAccounts.PROVIDER_ALIPAY, subject);
        if (userId != null) {
            UserRow u = accounts.get(userId);
            accounts.ensureCanLogin(u);
            accounts.markLogin(u, false);
            return new AlipayLoginResult(
                    LOGGED_IN, new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), false), null);
        }
        String token = Hashes.randomToken();
        limiter.redis().opsForValue().set(key(token), subject, BIND_TTL);
        return new AlipayLoginResult(PHONE_REQUIRED, null, token);
    }

    @Override
    public AuthApi.BuyerLoginResult bindPhone(AlipayBindPhoneCommand cmd) {
        loginMethods.require(LoginMethods.ALIPAY);
        String subject =
                blank(cmd.bindToken()) ? null : limiter.redis().opsForValue().get(key(cmd.bindToken()));
        if (subject == null) {
            throw new BizException(UserError.AUTH_SOCIAL_BIND_EXPIRED);
        }
        AuthApi.BuyerLoginResult r = blank(cmd.password())
                ? bySms(cmd)
                : passwords.login(new BuyerPasswordApi.PasswordLoginCommand(
                        cmd.phone(), cmd.password(), cmd.ip(), cmd.challengeToken()));
        // 证明了手机号是本人的之后才查冲突：不向没验证的人透露这个手机号绑没绑支付宝
        attach(r.userId(), subject);
        limiter.redis().delete(key(cmd.bindToken()));
        return r;
    }

    @Override
    public void link(long userId, String subject) {
        requireUsable(subject);
        accounts.ensureCanLogin(accounts.get(userId));
        attach(userId, subject);
    }

    /** 短信验证码确认：手机号已有账号即登录，没有则注册（顺序同微信绑定，cn-#28）。 */
    private AuthApi.BuyerLoginResult bySms(AlipayBindPhoneCommand cmd) {
        if (cmd.challengeId() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String phone = AuthService.requirePhone(cmd.phone());
        if (accounts.findByPhone(phone) == null) {
            // 将新建账号：邀约内测、注册同意与注册风控都在消耗验证码之前判定
            accounts.requireSignUpOpen(phone);
            loginMethods.requireSignUpAgreement(cmd.agreementAccepted());
            signUpRisk(phone, cmd.ip(), cmd.challengeToken());
        }
        otp.verifySms(cmd.challengeId(), phone, AuthService.PURPOSE_LOGIN, cmd.code());
        UserRow u = accounts.findByPhone(phone);
        if (u == null) {
            loginMethods.requireSignUpAgreement(cmd.agreementAccepted());
            u = accounts.registerByPhone(
                    phone,
                    UserAccounts.SOURCE_ALIPAY,
                    cmd.termsVersion(),
                    cmd.privacyVersion(),
                    cmd.ip(),
                    cmd.userAgent(),
                    AuthService.agreement(cmd.agreementAccepted(), cmd.channel()));
            return new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), true);
        }
        accounts.ensureCanLogin(u);
        accounts.markLogin(u, false);
        return new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), false);
    }

    /** 一个账号只绑一个支付宝，一个支付宝只属于一个账号；不替换。 */
    private void attach(long userId, String subject) {
        UserIdentityRow mine = accounts.identityOf(userId, UserAccounts.PROVIDER_ALIPAY);
        if (mine != null) {
            if (!subject.equals(mine.providerSubject)) {
                throw new BizException(UserError.AUTH_ALIPAY_ALREADY_BOUND);
            }
            return;
        }
        if (accounts.userByIdentity(UserAccounts.PROVIDER_ALIPAY, subject) != null) {
            throw new BizException(UserError.AUTH_ALIPAY_ALREADY_BOUND);
        }
        try {
            accounts.bindIdentity(userId, UserAccounts.PROVIDER_ALIPAY, subject);
        } catch (DuplicateKeyException e) {
            // 并发绑定同一个支付宝：唯一键挡下的那次按已绑定处理
            throw new BizException(UserError.AUTH_ALIPAY_ALREADY_BOUND);
        }
    }

    private void requireUsable(String subject) {
        loginMethods.require(LoginMethods.ALIPAY);
        if (blank(subject) || subject.length() > MAX_SUBJECT) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private void signUpRisk(String phone, String ip, String challengeToken) {
        String target = OtpService.phoneHash(phone);
        risk.require(
                new RiskApi.RiskAssessRequest(
                        "signup-alipay-" + Hashes.randomToken(16),
                        RiskApi.RiskScene.SIGN_UP,
                        "VISITOR",
                        target,
                        null,
                        null,
                        ip,
                        null,
                        null,
                        Map.of("phoneHash", target)),
                challengeToken);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String key(String token) {
        return "auth:alipay-bind:" + Hashes.sha256Hex(token);
    }
}
