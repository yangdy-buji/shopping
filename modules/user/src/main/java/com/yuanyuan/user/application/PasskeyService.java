package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.site.SiteBrand;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.PasskeyApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.DeviceLabels;
import com.yuanyuan.user.domain.PhoneNumbers;
import com.yuanyuan.user.infrastructure.PasskeyStore;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserRow;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 通行密钥登录、开通与删除（cn-#152）。挑战只在服务端保存、5 分钟有效、取出即删：登录的挑战绑定发起的浏览器，开通的挑战绑定账号与登录会话，
 * 两种键不同，不能互换。短信确认用独立的验证码用途，确认结果也只在服务端保存，绑定账号与登录会话。
 */
@Service
class PasskeyService implements PasskeyApi {

    static final String PURPOSE = "PASSKEY_MANAGE";
    static final Duration CHALLENGE_TTL = Duration.ofMinutes(5);
    static final Duration CONFIRMED_TTL = Duration.ofMinutes(10);
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final String LIMIT_KEY = "user.passkey.max-per-account";
    static final String IP_LIMIT_KEY = "user.passkey.ip-limit";
    static final int LIMIT = 10;
    static final int IP_LIMIT = 60;

    /** 规范里的传输方式；设备报来的其他值不存。 */
    private static final Set<String> TRANSPORTS = Set.of("usb", "nfc", "ble", "smart-card", "hybrid", "internal");

    private final PasskeySite site;
    private final LoginMethods loginMethods;
    private final PasskeyCeremonies ceremonies;
    private final PasskeyStore store;
    private final UserAccounts accounts;
    private final OtpService otp;
    private final RedisRateLimiter limiter;
    private final NotificationSendApi notifications;
    private final SysConfig config;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    PasskeyService(
            PasskeySite site,
            LoginMethods loginMethods,
            PasskeyCeremonies ceremonies,
            PasskeyStore store,
            UserAccounts accounts,
            OtpService otp,
            RedisRateLimiter limiter,
            NotificationSendApi notifications,
            SysConfig config,
            Clock clock) {
        this.site = site;
        this.loginMethods = loginMethods;
        this.ceremonies = ceremonies;
        this.store = store;
        this.accounts = accounts;
        this.otp = otp;
        this.limiter = limiter;
        this.notifications = notifications;
        this.config = config;
        this.clock = clock;
    }

    @Override
    public boolean available() {
        return site.usable();
    }

    // ---------- 登录 ----------

    @Override
    public LoginOptions loginOptions(String browserKey, String ip) {
        requireOpen();
        // 每次登录都要先取挑战，在这里限就限住了登录次数
        if (ip != null
                && !limiter.withinLimit("auth:passkey:ip:" + ip, config.getInt(IP_LIMIT_KEY, IP_LIMIT), WINDOW)) {
            throw new BizException(CommonError.COMMON_RATE_LIMITED);
        }
        byte[] challenge = randomBytes();
        put(loginKey(browserKey), encode(challenge), CHALLENGE_TTL);
        return new LoginOptions(challenge, site.rpId(), (int) CHALLENGE_TTL.toSeconds());
    }

    @Override
    public AuthApi.BuyerLoginResult login(LoginCommand cmd) {
        requireOpen();
        byte[] challenge = cmd.browserKey() == null ? null : take(loginKey(cmd.browserKey()));
        if (challenge == null) {
            throw new BizException(UserError.AUTH_PASSKEY_EXPIRED);
        }
        PasskeyStore.Row row = store.byCredential(cmd.credentialId()).orElseThrow(PasskeyService::failed);
        // 不输手机号的登录必须带账号标识，且与开通时一致
        if (cmd.userHandle() == null || !MessageDigest.isEqual(cmd.userHandle(), row.userHandle())) {
            throw failed();
        }
        PasskeyCeremonies.Asserted ok =
                ceremonies.authenticate(cmd, row, challenge).orElseThrow(PasskeyService::failed);
        UserRow u = accounts.get(row.userId());
        if (u == null) {
            throw failed();
        }
        accounts.ensureCanLogin(u);
        if (!store.touchLogin(row, ok.signCount(), ok.backedUp(), u.status, now())) {
            throw failed();
        }
        return new AuthApi.BuyerLoginResult(u.id, UserAccounts.displayName(u), false);
    }

    // ---------- 开通与管理 ----------

    @Override
    public PasskeyList list(long userId) {
        UserRow u = accounts.get(userId);
        boolean open = site.usable() && canConfirm(u);
        List<PasskeyItem> items =
                open ? store.ofUser(userId).stream().map(PasskeyService::item).toList() : List.of();
        return new PasskeyList(open, limit(), items);
    }

    @Override
    public CodeSent sendCode(long userId, String ip, String deviceId, String challengeToken) {
        UserRow u = requireOwner(userId);
        long id = otp.sendSms(u.phone, PURPOSE, ip, deviceId, u.id, challengeToken);
        return new CodeSent(id, PhoneNumbers.mask(u.phone), (int) OtpService.COOLDOWN.toSeconds());
    }

    @Override
    public void confirmCode(long userId, long authSessionId, long challengeId, String code) {
        UserRow u = requireOwner(userId);
        otp.verifySms(challengeId, u.phone, PURPOSE, code);
        put(confirmedKey(userId, authSessionId), "1", CONFIRMED_TTL);
    }

    @Override
    public RegistrationOptions registrationOptions(long userId, long authSessionId) {
        UserRow u = requireOwner(userId);
        requireConfirmed(userId, authSessionId);
        List<PasskeyStore.Row> existing = store.ofUser(userId);
        if (existing.size() >= limit()) {
            throw new BizException(UserError.AUTH_PASSKEY_LIMIT);
        }
        byte[] challenge = randomBytes();
        byte[] handle = existing.isEmpty() ? randomBytes() : existing.getFirst().userHandle();
        put(registerKey(userId, authSessionId), encode(challenge) + "." + encode(handle), CHALLENGE_TTL);
        return new RegistrationOptions(
                challenge,
                site.rpId(),
                SiteBrand.name(),
                handle,
                PhoneNumbers.mask(u.phone),
                PasskeyCeremonies.ALGORITHMS,
                existing.stream()
                        .map(r -> new Existing(r.credentialId(), split(r.transports())))
                        .toList(),
                (int) CHALLENGE_TTL.toSeconds());
    }

    @Override
    public PasskeyItem register(RegisterCommand cmd) {
        UserRow u = requireOwner(cmd.userId());
        requireConfirmed(cmd.userId(), cmd.authSessionId());
        String pending = takeText(registerKey(cmd.userId(), cmd.authSessionId()));
        if (pending == null) {
            throw new BizException(UserError.AUTH_PASSKEY_EXPIRED);
        }
        int dot = pending.indexOf('.');
        PasskeyCeremonies.Registered made = ceremonies
                .register(cmd, decode(pending.substring(0, dot)))
                .orElseThrow(() -> new BizException(UserError.AUTH_PASSKEY_INVALID));
        LocalDateTime now = now();
        PasskeyStore.Row row = new PasskeyStore.Row(
                0,
                u.id,
                decode(pending.substring(dot + 1)),
                made.credentialId(),
                made.credentialData(),
                made.signCount(),
                made.backupEligible(),
                made.backedUp(),
                transports(cmd.transports()),
                DeviceLabels.from(cmd.userAgent()),
                now,
                null);
        long id;
        try {
            id = store.insertWithinLimit(row, u.status, limit())
                    .orElseThrow(() -> new BizException(UserError.AUTH_PASSKEY_LIMIT));
        } catch (DuplicateKeyException e) {
            throw new BizException(UserError.AUTH_PASSKEY_EXISTS);
        }
        notifyOwner(u.id, "AUTH_PASSKEY_ADDED", id, row.label());
        return new PasskeyItem(id, row.label(), now.toInstant(ZoneOffset.UTC), null, row.credentialId());
    }

    @Override
    public void remove(long userId, long authSessionId, long passkeyId) {
        requireOwner(userId);
        requireConfirmed(userId, authSessionId);
        PasskeyStore.Row row = store.ofUser(userId).stream()
                .filter(r -> r.id() == passkeyId)
                .findFirst()
                .orElseThrow(() -> new BizException(UserError.AUTH_PASSKEY_NOT_FOUND));
        if (!store.delete(userId, passkeyId)) {
            throw new BizException(UserError.AUTH_PASSKEY_NOT_FOUND);
        }
        notifyOwner(userId, "AUTH_PASSKEY_REMOVED", passkeyId, row.label());
    }

    // ---------- 内部 ----------

    private void requireOpen() {
        loginMethods.require(LoginMethods.PASSKEY);
        if (!site.usable()) {
            throw new BizException(UserError.AUTH_LOGIN_METHOD_DISABLED);
        }
    }

    /** 短信确认要发到手机号，没有手机号的账号不能开通。 */
    private UserRow requireOwner(long userId) {
        requireOpen();
        UserRow u = accounts.get(userId);
        if (!canConfirm(u)) {
            throw new BizException(UserError.AUTH_LOGIN_METHOD_DISABLED);
        }
        accounts.ensureCanLogin(u);
        return u;
    }

    /** 开启与删除要用短信确认本人：没有手机号、或收不到短信的测试账号（cn-#157）不能用。 */
    private static boolean canConfirm(UserRow u) {
        return u != null && u.phone != null && !PhoneNumbers.isTestNumber(u.phone);
    }

    private void requireConfirmed(long userId, long authSessionId) {
        if (limiter.redis().opsForValue().get(confirmedKey(userId, authSessionId)) == null) {
            throw new BizException(UserError.AUTH_PASSKEY_VERIFY_REQUIRED);
        }
    }

    private void notifyOwner(long userId, String template, long passkeyId, String device) {
        notifications.sendNow(new NotificationSendApi.SendNowCommand(
                "INBOX:" + template + "-" + passkeyId,
                template,
                "INBOX",
                "BUYER",
                userId,
                null,
                Map.of("device", device, "link", "/account/passkeys")));
    }

    private int limit() {
        return config.getInt(LIMIT_KEY, LIMIT);
    }

    private static PasskeyItem item(PasskeyStore.Row r) {
        return new PasskeyItem(
                r.id(),
                r.label(),
                r.createdAt().toInstant(ZoneOffset.UTC),
                r.lastUsedAt() == null ? null : r.lastUsedAt().toInstant(ZoneOffset.UTC),
                r.credentialId());
    }

    static String transports(List<String> reported) {
        return reported == null
                ? ""
                : String.join(
                        ",",
                        reported.stream()
                                .filter(t -> t != null && TRANSPORTS.contains(t))
                                .distinct()
                                .sorted()
                                .toList());
    }

    private static List<String> split(String transports) {
        return transports.isEmpty() ? List.of() : Arrays.asList(transports.split(","));
    }

    private static BizException failed() {
        return new BizException(UserError.AUTH_PASSKEY_FAILED);
    }

    private static String loginKey(String browserKey) {
        return "auth:passkey:login:" + Hashes.sha256Hex(browserKey);
    }

    private static String registerKey(long userId, long authSessionId) {
        return "auth:passkey:register:" + userId + ":" + authSessionId;
    }

    private static String confirmedKey(long userId, long authSessionId) {
        return "auth:passkey:confirmed:" + userId + ":" + authSessionId;
    }

    private void put(String key, String value, Duration ttl) {
        limiter.redis().opsForValue().set(key, value, ttl);
    }

    /** 取出即删，同一挑战并发提交只有一次能用。 */
    private String takeText(String key) {
        return limiter.redis().opsForValue().getAndDelete(key);
    }

    private byte[] take(String key) {
        String v = takeText(key);
        return v == null ? null : decode(v);
    }

    private byte[] randomBytes() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return b;
    }

    private static String encode(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] decode(String s) {
        return Base64.getUrlDecoder().decode(s);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
