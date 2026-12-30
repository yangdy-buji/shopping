package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.user.api.TestAccountApi;
import com.yuanyuan.user.domain.PhoneNumbers;
import com.yuanyuan.user.infrastructure.BuyerPasswordStore;
import com.yuanyuan.user.infrastructure.PasswordHasher;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 测试账号的新建与重设密码（cn-#157）；只接受 142 号段，不能拿来改真实买家的密码。 */
@Service
class TestAccountService implements TestAccountApi {

    private final UserAccounts accounts;
    private final BuyerPasswordStore store;
    private final PasswordHasher hasher;
    private final LoginSessions sessions;
    private final RedisRateLimiter limiter;
    private final Clock clock;

    TestAccountService(
            UserAccounts accounts,
            BuyerPasswordStore store,
            PasswordHasher hasher,
            LoginSessions sessions,
            RedisRateLimiter limiter,
            Clock clock) {
        this.accounts = accounts;
        this.store = store;
        this.hasher = hasher;
        this.sessions = sessions;
        this.limiter = limiter;
        this.clock = clock;
    }

    @Override
    @Transactional
    public Saved save(String phone, String password, String termsVersion, String privacyVersion) {
        String e164 = PhoneNumbers.normalize(phone, SiteContext.chinaSite());
        if (!PhoneNumbers.isTestNumber(e164)) {
            throw new IllegalArgumentException("test accounts must use a +86 142 number on the China site");
        }
        BuyerPasswordService.requireStrong(password, e164);
        UserRow u = accounts.findByPhone(e164);
        boolean created = u == null;
        if (created) {
            u = accounts.registerByPhone(e164, UserAccounts.SOURCE_TEST, termsVersion, privacyVersion, null, null);
        } else {
            accounts.ensureCanLogin(u);
        }
        String current = store.hashOf(u.id).orElse(null);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        if (!store.replace(u.id, current, u.status, hasher.hash(password), now)) {
            throw new BizException(CommonError.COMMON_CONFLICT);
        }
        if (!created) {
            // 换密码后旧密码登录的设备全部退出（0 不是任何会话的 id）
            sessions.revokeOthers("BUYER", u.id, 0);
        }
        limiter.reset("auth:pwd:fail:" + OtpService.phoneHash(e164));
        return new Saved(u.id, created);
    }
}
