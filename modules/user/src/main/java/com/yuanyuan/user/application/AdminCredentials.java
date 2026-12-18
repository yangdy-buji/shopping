package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.site.SiteBrand;
import com.yuanyuan.user.api.AuthApi.AdminLoginCommand;
import com.yuanyuan.user.api.AuthApi.AdminLoginResult;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.domain.EmailAddresses;
import com.yuanyuan.user.domain.Totp;
import com.yuanyuan.user.infrastructure.AdminAccountMapper;
import com.yuanyuan.user.infrastructure.AdminAccountRow;
import com.yuanyuan.user.infrastructure.PasswordHasher;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

/**
 * 员工登录（API 与鉴权规范 §8）：邮箱 + Argon2id 密码 + 强制 TOTP。
 * <ul>
 *   <li>未绑定 TOTP：密码通过后返回 MFA_ENROLL_REQUIRED 与一次性绑定令牌（10 分钟），绑定成功才登录</li>
 *   <li>同一 TOTP 步长的码只能用一次（防重放）</li>
 *   <li>按邮箱 15 分钟 10 次、按 IP 15 分钟 50 次限流；失败统一提示，不区分账号是否存在</li>
 *   <li>PASSPORT 模式（变更 5-#785）：只接受开关开启时的应急账号，见 {@link BreakGlassPolicy}</li>
 * </ul>
 *
 * <p>写库一律只更新本操作涉及的列（UpdateWrapper），不用 updateById 整行回写：登录要做 Argon2 比对（数百毫秒），
 * 期间管理员可能停用账号或重置凭证，整行回写会把读到的旧 status / password_hash / mfa_secret_enc 写回，使停用或重置失效。
 */
@Component
class AdminCredentials {

    /** 验证器里显示的发行方：站点品牌名 + Admin（如 VS Goods Admin；后台验收 2026-12-18 D1，已绑定的验证器不受影响）。 */
    static String issuer() {
        return SiteBrand.name() + " Admin";
    }

    private static final Duration ENROLL_TTL = Duration.ofMinutes(10);
    private static final Duration LOGIN_WINDOW = Duration.ofMinutes(15);
    static final int MIN_PASSWORD_LENGTH = 12;

    private final AdminAccountMapper accounts;
    private final PasswordHasher passwords;
    private final SecretCipher cipher;
    private final RedisRateLimiter limiter;
    private final AdminPermissions permissions;
    private final BreakGlassPolicy breakGlass;
    private final Clock clock;

    AdminCredentials(
            AdminAccountMapper accounts,
            PasswordHasher passwords,
            SecretCipher cipher,
            RedisRateLimiter limiter,
            AdminPermissions permissions,
            BreakGlassPolicy breakGlass,
            Clock clock) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.cipher = cipher;
        this.limiter = limiter;
        this.permissions = permissions;
        this.breakGlass = breakGlass;
        this.clock = clock;
    }

    AdminLoginResult login(AdminLoginCommand cmd) {
        String email = EmailAddresses.normalize(cmd.email());
        String window = String.valueOf(clock.millis() / LOGIN_WINDOW.toMillis());
        if (!limiter.withinLimit(
                        "admin-login:email:" + Hashes.emailHash(email == null ? "" : email) + ":" + window,
                        10,
                        LOGIN_WINDOW)
                || (cmd.ip() != null
                        && !limiter.withinLimit("admin-login:ip:" + cmd.ip() + ":" + window, 50, LOGIN_WINDOW))) {
            throw new BizException(CommonError.COMMON_RATE_LIMITED);
        }
        AdminAccountRow a =
                email == null ? null : accounts.selectOne(new QueryWrapper<AdminAccountRow>().eq("login_email", email));
        boolean passwordOk =
                passwords.matches(cmd.password() == null ? "" : cmd.password(), a == null ? null : a.passwordHash);
        // PASSPORT 模式下只接受应急账号：与密码错误同一失败、同一时机（Argon2 比对之后、绑定 TOTP 之前），不暴露谁是应急账号
        if (a == null || !passwordOk || !AdminStatus.ACTIVE.is(a.status) || !breakGlass.admits(a)) {
            throw new BizException(UserError.AUTH_LOGIN_FAILED);
        }
        if (a.mfaSecretEnc == null) {
            String secret = Totp.newSecret();
            String token = Hashes.randomToken();
            limiter.redis().opsForValue().set(enrollKey(token), a.id + ":" + secret, ENROLL_TTL);
            return new AdminLoginResult(
                    "MFA_ENROLL_REQUIRED",
                    a.id,
                    a.name,
                    null,
                    false,
                    token,
                    Totp.otpauthUri(issuer(), a.loginEmail, secret),
                    secret,
                    false);
        }
        String secret = new String(cipher.decrypt(a.mfaSecretEnc), StandardCharsets.UTF_8);
        if (!acceptTotp(a.id, secret, cmd.totp())) {
            throw new BizException(UserError.AUTH_LOGIN_FAILED);
        }
        return loggedIn(a);
    }

    AdminLoginResult enroll(String enrollToken, String totp) {
        String v = enrollToken == null ? null : limiter.redis().opsForValue().getAndDelete(enrollKey(enrollToken));
        if (v == null) {
            throw new BizException(UserError.AUTH_MFA_ENROLL_EXPIRED);
        }
        long accountId = Long.parseLong(v.substring(0, v.indexOf(':')));
        String secret = v.substring(v.indexOf(':') + 1);
        AdminAccountRow a = accounts.selectById(accountId);
        // 令牌签发后账号被取消应急标记或开关被关闭：同样作废
        if (a == null
                || !AdminStatus.ACTIVE.is(a.status)
                || !breakGlass.admits(a)
                || !acceptTotp(accountId, secret, totp)) {
            // 令牌已作废：绑定失败须重新登录，避免对同一令牌暴力尝试
            throw new BizException(UserError.AUTH_LOGIN_FAILED);
        }
        // 条件更新：仍未绑定且仍为 ACTIVE 才写入；并发的另一次绑定已成功或账号刚被停用时作废本次绑定
        int bound = accounts.update(
                null,
                new UpdateWrapper<AdminAccountRow>()
                        .eq("id", accountId)
                        .eq("status", AdminStatus.ACTIVE.name())
                        .isNull("mfa_secret_enc")
                        .set("mfa_secret_enc", cipher.encrypt(secret.getBytes(StandardCharsets.UTF_8)))
                        .set("updated_at", now())
                        .setSql("version = version + 1"));
        if (bound == 0) {
            throw new BizException(UserError.AUTH_LOGIN_FAILED);
        }
        return loggedIn(a);
    }

    void changePassword(long accountId, String current, String next) {
        AdminAccountRow a = accounts.selectById(accountId);
        if (a == null || !passwords.matches(current == null ? "" : current, a.passwordHash)) {
            throw new BizException(UserError.AUTH_LOGIN_FAILED);
        }
        requireStrong(next);
        // 以读到的旧哈希为条件：比对期间管理员重置了凭证则本次改密失败，不覆盖重置结果
        int changed = accounts.update(
                null,
                new UpdateWrapper<AdminAccountRow>()
                        .eq("id", accountId)
                        .eq("password_hash", a.passwordHash)
                        .set("password_hash", passwords.hash(next))
                        .set("must_change_password", false)
                        .set("updated_at", now())
                        .setSql("version = version + 1"));
        if (changed == 0) {
            throw new BizException(UserError.AUTH_LOGIN_FAILED);
        }
    }

    static void requireStrong(String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new BizException(UserError.AUTH_PASSWORD_TOO_WEAK);
        }
    }

    private boolean acceptTotp(long accountId, String secret, String code) {
        long step = Totp.verify(secret, code, clock.instant().getEpochSecond());
        if (step < 0) {
            return false;
        }
        // 同一步长只接受一次；键过期时间覆盖 ±1 步的窗口
        return limiter.tryAcquireCooldown(
                "admin-totp:" + accountId + ":" + step, Duration.ofSeconds(Totp.STEP_SECONDS * 3L));
    }

    private AdminLoginResult loggedIn(AdminAccountRow a) {
        // 以 ACTIVE 为条件：比对期间账号被停用（其会话已被清除）则不再建立新会话
        int touched = accounts.update(
                null,
                new UpdateWrapper<AdminAccountRow>()
                        .eq("id", a.id)
                        .eq("status", AdminStatus.ACTIVE.name())
                        .set("last_login_at", now()));
        if (touched == 0) {
            throw new BizException(UserError.AUTH_LOGIN_FAILED);
        }
        return new AdminLoginResult(
                "LOGGED_IN",
                a.id,
                a.name,
                permissions.resolve(a.id),
                Boolean.TRUE.equals(a.mustChangePassword),
                null,
                null,
                null,
                breakGlass.isBreakGlassLogin(a));
    }

    private static String enrollKey(String token) {
        return "admin-mfa-enroll:" + Hashes.sha256Hex(token);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
