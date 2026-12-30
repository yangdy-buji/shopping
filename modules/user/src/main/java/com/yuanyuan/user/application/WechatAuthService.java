package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.BuyerPasswordApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.api.WechatAuthApi;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserIdentityRow;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 微信登录与首次绑定手机号（中国站 cn-#13、cn-#28；网站扫码 cn-#129），见 {@link WechatAuthApi}。 */
@Service
class WechatAuthService implements WechatAuthApi {

    static final Duration BIND_TTL = Duration.ofMinutes(10);
    private static final Set<String> APPS = Set.of("miniprogram", "h5", "app", "web");

    private final UserAccounts accounts;
    private final OtpService otp;
    private final BuyerPasswordApi passwords;
    private final RiskGate risk;
    private final RedisRateLimiter limiter;
    private final LoginMethods loginMethods;

    WechatAuthService(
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
    @Transactional
    public WechatLoginResult login(WechatLoginCommand cmd) {
        requireUsable(cmd);
        String unionid = blank(cmd.unionid()) ? null : cmd.unionid();
        Long userId = unionid == null ? null : accounts.userByIdentity(UserAccounts.PROVIDER_WECHAT, unionid);
        if (userId == null) {
            userId = accounts.userByOpenid(cmd.appId(), cmd.openid());
        }
        if (userId != null) {
            UserRow u = accounts.get(userId);
            accounts.ensureCanLogin(u);
            attach(u.id, cmd.app(), cmd.appId(), cmd.openid(), unionid);
            accounts.markLogin(u, false);
            return new WechatLoginResult(
                    LOGGED_IN, new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), false), null);
        }
        String token = Hashes.randomToken();
        limiter.redis()
                .opsForValue()
                .set(
                        key(token),
                        String.join("|", cmd.app(), cmd.appId(), cmd.openid(), unionid == null ? "" : unionid),
                        BIND_TTL);
        return new WechatLoginResult(PHONE_REQUIRED, null, token);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<String> openidOf(long userId, String appId) {
        if (blank(appId)) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(accounts.openidOf(userId, appId));
    }

    @Override
    public String pendingOpenid(String bindToken, String appId) {
        PendingBind pending = pending(bindToken);
        if (blank(appId) || !appId.equals(pending.appId())) {
            throw new BizException(UserError.AUTH_SOCIAL_BIND_EXPIRED);
        }
        return pending.openid();
    }

    @Override
    @Transactional
    public AuthApi.BuyerLoginResult bindPhone(WechatBindPhoneCommand cmd) {
        loginMethods.require(LoginMethods.WECHAT);
        PendingBind pending = pending(cmd.bindToken());
        String phone = AuthService.requirePhone(cmd.phone());
        UserRow u = accounts.findByPhone(phone);
        if (u == null) {
            accounts.requireSignUpOpen(phone);
            // 手机号还没有账号、将新建：先校验注册同意（cn-#63），再过注册风控与验证码
            loginMethods.requireSignUpAgreement(cmd.agreementAccepted());
            signUpRisk(phone, cmd.ip(), cmd.challengeToken());
        }
        if (!cmd.phoneVerified()) {
            if (cmd.challengeId() == null) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
            }
            otp.verifySms(cmd.challengeId(), phone, AuthService.PURPOSE_LOGIN, cmd.code());
            u = accounts.findByPhone(phone);
        }
        boolean created = false;
        if (u == null) {
            loginMethods.requireSignUpAgreement(cmd.agreementAccepted());
            u = accounts.registerByPhone(
                    phone,
                    UserAccounts.SOURCE_WECHAT,
                    cmd.termsVersion(),
                    cmd.privacyVersion(),
                    cmd.ip(),
                    cmd.userAgent(),
                    AuthService.agreement(cmd.agreementAccepted(), cmd.channel()));
            created = true;
        } else {
            accounts.ensureCanLogin(u);
        }
        attach(u.id, pending.app(), pending.appId(), pending.openid(), pending.unionid());
        limiter.redis().delete(key(cmd.bindToken()));
        if (!created) {
            accounts.markLogin(u, false);
        }
        return new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), created);
    }

    /** 不开事务：密码的失败计次必须落库，不能随异常回滚（同 {@link AlipayAuthService}）。 */
    @Override
    public AuthApi.BuyerLoginResult bindByPassword(WechatBindPasswordCommand cmd) {
        loginMethods.require(LoginMethods.WECHAT);
        PendingBind pending = pending(cmd.bindToken());
        AuthApi.BuyerLoginResult r = passwords.login(
                new BuyerPasswordApi.PasswordLoginCommand(cmd.phone(), cmd.password(), cmd.ip(), cmd.challengeToken()));
        attach(r.userId(), pending.app(), pending.appId(), pending.openid(), pending.unionid());
        limiter.redis().delete(key(cmd.bindToken()));
        return r;
    }

    @Override
    @Transactional
    public void link(long userId, WechatLoginCommand cmd) {
        requireUsable(cmd);
        if (blank(cmd.unionid())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        accounts.ensureCanLogin(accounts.get(userId));
        attach(userId, cmd.app(), cmd.appId(), cmd.openid(), cmd.unionid());
    }

    private void requireUsable(WechatLoginCommand cmd) {
        loginMethods.require(LoginMethods.WECHAT);
        if (cmd.app() == null || !APPS.contains(cmd.app()) || blank(cmd.appId()) || blank(cmd.openid())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    /** 等待绑定手机号的微信身份（绑定令牌对应的 Redis 值）。 */
    private record PendingBind(String app, String appId, String openid, String unionid) {}

    private PendingBind pending(String bindToken) {
        String stored = blank(bindToken) ? null : limiter.redis().opsForValue().get(key(bindToken));
        if (stored == null) {
            throw new BizException(UserError.AUTH_SOCIAL_BIND_EXPIRED);
        }
        String[] p = stored.split("\\|", -1);
        return new PendingBind(p[0], p[1], p[2], p[3].isEmpty() ? null : p[3]);
    }

    /** 记 unionid（有且未记时）与本端 openid；账号已有别的 unionid、或 unionid / openid 属于别的账号时拒绝，不替换。 */
    private void attach(long userId, String app, String appId, String openid, String unionid) {
        try {
            attachIdentity(userId, unionid);
            accounts.linkOpenid(userId, app, appId, openid);
        } catch (DuplicateKeyException e) {
            // 并发绑定同一个微信：唯一键挡下的那次按已绑定处理
            throw new BizException(UserError.AUTH_WECHAT_ALREADY_BOUND);
        }
    }

    private void attachIdentity(long userId, String unionid) {
        if (unionid != null) {
            UserIdentityRow mine = accounts.identityOf(userId, UserAccounts.PROVIDER_WECHAT);
            if (mine == null) {
                Long owner = accounts.userByIdentity(UserAccounts.PROVIDER_WECHAT, unionid);
                if (owner != null && owner != userId) {
                    throw new BizException(UserError.AUTH_WECHAT_ALREADY_BOUND);
                }
                if (owner == null) {
                    accounts.bindIdentity(userId, UserAccounts.PROVIDER_WECHAT, unionid);
                }
            } else if (!unionid.equals(mine.providerSubject)) {
                throw new BizException(UserError.AUTH_WECHAT_ALREADY_BOUND);
            }
        }
    }

    private void signUpRisk(String phone, String ip, String challengeToken) {
        String target = OtpService.phoneHash(phone);
        risk.require(
                new RiskApi.RiskAssessRequest(
                        "signup-wechat-" + Hashes.randomToken(16),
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
        return "auth:wechat-bind:" + Hashes.sha256Hex(token);
    }
}
