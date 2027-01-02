package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.testing.SoftAuthenticator;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.PasskeyApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.PasskeyStore;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 通行密钥（cn-#152）：真实校验签名，只替掉库与 Redis。 */
class PasskeyServiceTest {

    static final String RP = "vsshop.test";
    static final String ORIGIN = "https://www.vsshop.test";
    static final long USER = 7;
    static final long SESSION = 70;

    final Map<String, String> redis = new HashMap<>();
    final List<PasskeyStore.Row> rows = new ArrayList<>();
    final PasskeyStore store = mock(PasskeyStore.class);
    final UserAccounts accounts = mock(UserAccounts.class);
    final OtpService otp = mock(OtpService.class);
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class);
    final NotificationSendApi notifications = mock(NotificationSendApi.class);
    final SoftAuthenticator phone = new SoftAuthenticator(RP, ORIGIN);
    int limit = 10;
    PasskeyService svc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate template = mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(limiter.redis()).thenReturn(template);
        when(template.opsForValue()).thenReturn(ops);
        when(ops.get(any())).thenAnswer(i -> redis.get(i.<String>getArgument(0)));
        when(ops.getAndDelete(any())).thenAnswer(i -> redis.remove(i.<String>getArgument(0)));
        org.mockito.Mockito.doAnswer(i -> redis.put(i.getArgument(0), i.getArgument(1)))
                .when(ops)
                .set(anyString(), anyString(), any(Duration.class));
        when(limiter.withinLimit(anyString(), anyInt(), any())).thenReturn(true);
        when(accounts.get(USER)).thenReturn(user("NORMAL"));

        when(store.ofUser(USER)).thenAnswer(i -> List.copyOf(rows));
        when(store.byCredential(any()))
                .thenAnswer(i -> rows.stream()
                        .filter(r -> Arrays.equals(r.credentialId(), i.getArgument(0)))
                        .findFirst());
        when(store.insertWithinLimit(any(), anyString(), anyInt())).thenAnswer(i -> {
            PasskeyStore.Row r = i.getArgument(0);
            if (rows.size() >= i.<Integer>getArgument(2)) {
                return Optional.empty();
            }
            rows.add(withCount(r, 100 + rows.size(), r.signCount()));
            return Optional.of(100L + rows.size() - 1);
        });
        when(store.touchLogin(any(), anyLong(), org.mockito.ArgumentMatchers.anyBoolean(), anyString(), any()))
                .thenAnswer(i -> {
                    PasskeyStore.Row r = i.getArgument(0);
                    rows.replaceAll(x -> x.id() == r.id() ? withCount(x, x.id(), i.getArgument(1)) : x);
                    return true;
                });
        svc = service(ORIGIN, "password", "passkey");
    }

    PasskeyService service(String origins, String... methods) {
        LoginMethods m = new LoginMethods(List.of(methods));
        PasskeySite site = new PasskeySite(m, RP, List.of(origins.split(",")));
        return new PasskeyService(
                site,
                m,
                new PasskeyCeremonies(site),
                store,
                accounts,
                otp,
                limiter,
                notifications,
                key -> key.equals(PasskeyService.LIMIT_KEY) ? Optional.of(String.valueOf(limit)) : Optional.empty(),
                Clock.fixed(Instant.parse("2026-12-29T00:00:00Z"), ZoneOffset.UTC));
    }

    static UserRow user(String status) {
        UserRow u = new UserRow();
        u.id = USER;
        u.phone = "+8613800138000";
        u.status = status;
        return u;
    }

    static PasskeyStore.Row withCount(PasskeyStore.Row r, long id, long count) {
        return new PasskeyStore.Row(
                id,
                r.userId(),
                r.userHandle(),
                r.credentialId(),
                r.credentialData(),
                count,
                r.backupEligible(),
                r.backedUp(),
                r.transports(),
                r.label(),
                r.createdAt(),
                null);
    }

    static void assertRejected(ErrorCode code, Runnable r) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code.code()));
    }

    PasskeyApi.PasskeyItem add(SoftAuthenticator device) {
        svc.confirmCode(USER, SESSION, 11, "123456");
        return submit(device, svc.registrationOptions(USER, SESSION).challenge(), SESSION);
    }

    PasskeyApi.PasskeyItem submit(SoftAuthenticator device, byte[] challenge, long session) {
        SoftAuthenticator.Attestation a = device.create(challenge);
        return svc.register(new PasskeyApi.RegisterCommand(
                USER,
                session,
                a.clientDataJson(),
                a.attestationObject(),
                List.of("internal", "bogus,x"),
                "Mozilla/5.0 (iPhone) Safari/605"));
    }

    PasskeyApi.LoginCommand assertion(String browser, byte[] challenge) {
        SoftAuthenticator.Assertion a = phone.get(challenge);
        return new PasskeyApi.LoginCommand(
                browser,
                phone.credentialId,
                rows.getFirst().userHandle(),
                a.clientDataJson(),
                a.authenticatorData(),
                a.signature());
    }

    long signIn() {
        return svc.login(assertion("b1", svc.loginOptions("b1", "1.1.1.1").challenge()))
                .userId();
    }

    void refusedWhen(ErrorCode code, Consumer<SoftAuthenticator> change) {
        change.accept(phone);
        byte[] challenge = svc.loginOptions("b1", "1.1.1.1").challenge();
        assertRejected(code, () -> svc.login(assertion("b1", challenge)));
        verify(store, never()).touchLogin(any(), anyLong(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any());
    }

    // ---------- 正常流程 ----------

    @Test
    void addsADeviceAfterTheTextCodeAndSignsIn() {
        PasskeyApi.PasskeyItem item = add(phone);
        assertThat(item.label()).contains("Safari");
        assertThat(rows.getFirst().transports()).isEqualTo("internal");
        // 交给设备的账号标识不含手机号与用户 id
        assertThat(rows.getFirst().userHandle()).hasSize(32);
        verify(otp).verifySms(11, "+8613800138000", "PASSKEY_MANAGE", "123456");
        verify(notifications).sendNow(argThat(c -> c.toString().contains("AUTH_PASSKEY_ADDED")));

        assertThat(signIn()).isEqualTo(USER);
        // 同步型通行密钥签名计数恒为 0，可以反复登录
        assertThat(signIn()).isEqualTo(USER);
        // 页面靠凭证 id 认出本机：开通结果与列表都带
        assertThat(item.credentialId()).isEqualTo(phone.credentialId);
        assertThat(svc.list(USER).items())
                .singleElement()
                .satisfies(i -> assertThat(i.credentialId()).isEqualTo(phone.credentialId));
    }

    @Test
    void secondDeviceSharesTheAccountHandleAndExcludesTheFirst() {
        add(phone);
        PasskeyApi.RegistrationOptions o = svc.registrationOptions(USER, SESSION);
        assertThat(o.userHandle()).isEqualTo(rows.getFirst().userHandle());
        assertThat(o.exclude()).singleElement().satisfies(e -> {
            assertThat(e.credentialId()).isEqualTo(phone.credentialId);
            assertThat(e.transports()).containsExactly("internal");
        });
        assertThat(o.accountName()).isEqualTo("138****8000");
    }

    // ---------- 开通与删除要先确认本人 ----------

    @Test
    void changesNeedTheTextCodeInTheSameSession() {
        assertRejected(UserError.AUTH_PASSKEY_VERIFY_REQUIRED, () -> svc.registrationOptions(USER, SESSION));
        PasskeyApi.PasskeyItem item = add(phone);
        long otherSession = 71;
        assertRejected(UserError.AUTH_PASSKEY_VERIFY_REQUIRED, () -> svc.registrationOptions(USER, otherSession));
        assertRejected(UserError.AUTH_PASSKEY_VERIFY_REQUIRED, () -> svc.remove(USER, otherSession, item.id()));
        verify(store, never()).delete(anyLong(), anyLong());
    }

    @Test
    void wrongTextCodeDoesNotUnlockChanges() {
        doThrow(new BizException(UserError.AUTH_OTP_INVALID))
                .when(otp)
                .verifySms(anyLong(), anyString(), anyString(), eq("000000"));
        assertRejected(UserError.AUTH_OTP_INVALID, () -> svc.confirmCode(USER, SESSION, 11, "000000"));
        assertRejected(UserError.AUTH_PASSKEY_VERIFY_REQUIRED, () -> svc.registrationOptions(USER, SESSION));
    }

    @Test
    void removesOnlyOwnDevices() {
        PasskeyApi.PasskeyItem item = add(phone);
        assertRejected(UserError.AUTH_PASSKEY_NOT_FOUND, () -> svc.remove(USER, SESSION, 999));
        when(store.delete(USER, item.id())).thenReturn(true);
        svc.remove(USER, SESSION, item.id());
        verify(notifications).sendNow(argThat(c -> c.toString().contains("AUTH_PASSKEY_REMOVED")));
    }

    @Test
    void stopsAtTheConfiguredLimit() {
        limit = 1;
        svc.confirmCode(USER, SESSION, 11, "123456");
        byte[] first = svc.registrationOptions(USER, SESSION).challenge();
        submit(phone, first, SESSION);
        assertRejected(UserError.AUTH_PASSKEY_LIMIT, () -> svc.registrationOptions(USER, SESSION));
    }

    @Test
    void registrationChallengeWorksOnceAndOnlyFromOurSite() {
        svc.confirmCode(USER, SESSION, 11, "123456");
        byte[] challenge = svc.registrationOptions(USER, SESSION).challenge();
        phone.origin = "https://evil.test";
        assertRejected(UserError.AUTH_PASSKEY_INVALID, () -> submit(phone, challenge, SESSION));
        phone.origin = ORIGIN;
        assertRejected(UserError.AUTH_PASSKEY_EXPIRED, () -> submit(phone, challenge, SESSION));
        // 设备没确认本人（没验指纹、面容或锁屏密码）
        phone.flags = SoftAuthenticator.UP;
        byte[] again = svc.registrationOptions(USER, SESSION).challenge();
        assertRejected(UserError.AUTH_PASSKEY_INVALID, () -> submit(phone, again, SESSION));
        assertThat(rows).isEmpty();
    }

    @Test
    void garbageFromTheDeviceIsRefusedNotAnError() {
        svc.confirmCode(USER, SESSION, 11, "123456");
        svc.registrationOptions(USER, SESSION);
        assertRejected(
                UserError.AUTH_PASSKEY_INVALID,
                () -> svc.register(
                        new PasskeyApi.RegisterCommand(USER, SESSION, new byte[] {1}, new byte[] {2, 3}, null, null)));
    }

    /** 裸域名（不带 www）打开的是同一个站点：在哪个地址开启都能在另一个地址登录。 */
    @Test
    void worksOnTheBareDomainToo() {
        add(phone);
        phone.origin = "https://" + RP;
        assertThat(signIn()).isEqualTo(USER);
        phone.origin = "http://" + RP;
        byte[] challenge = svc.loginOptions("b1", "1.1.1.1").challenge();
        assertRejected(UserError.AUTH_PASSKEY_FAILED, () -> svc.login(assertion("b1", challenge)));
    }

    // ---------- 登录拒绝 ----------

    @Test
    void refusesOtherOrigins() {
        add(phone);
        refusedWhen(UserError.AUTH_PASSKEY_FAILED, p -> p.origin = "https://admin.vsshop.test");
    }

    @Test
    void refusesOtherDomains() {
        add(phone);
        refusedWhen(UserError.AUTH_PASSKEY_FAILED, p -> p.rpId = "other.test");
    }

    @Test
    void refusesWhenTheDeviceDidNotVerifyThePerson() {
        add(phone);
        refusedWhen(UserError.AUTH_PASSKEY_FAILED, p -> p.flags = SoftAuthenticator.UP);
    }

    @Test
    void refusesACounterThatWentBack() {
        phone.signCount = 5;
        add(phone);
        refusedWhen(UserError.AUTH_PASSKEY_FAILED, p -> p.signCount = 5);
    }

    @Test
    void challengeWorksOnceAndOnlyInTheBrowserThatAskedForIt() {
        add(phone);
        byte[] challenge = svc.loginOptions("b1", "1.1.1.1").challenge();
        PasskeyApi.LoginCommand stolen = assertion("b2", challenge);
        assertRejected(UserError.AUTH_PASSKEY_EXPIRED, () -> svc.login(stolen));
        assertRejected(UserError.AUTH_PASSKEY_EXPIRED, () -> svc.login(assertion(null, challenge)));
        PasskeyApi.LoginCommand own = assertion("b1", challenge);
        assertThat(svc.login(own).userId()).isEqualTo(USER);
        assertRejected(UserError.AUTH_PASSKEY_EXPIRED, () -> svc.login(own));
    }

    @Test
    void registrationChallengeCannotSignIn() {
        add(phone);
        byte[] forRegistration = svc.registrationOptions(USER, SESSION).challenge();
        assertRejected(UserError.AUTH_PASSKEY_EXPIRED, () -> svc.login(assertion("b1", forRegistration)));
        svc.loginOptions("b1", "1.1.1.1");
        assertRejected(UserError.AUTH_PASSKEY_FAILED, () -> svc.login(assertion("b1", forRegistration)));
    }

    @Test
    void unknownDeviceForeignHandleAndWrongKeyLookTheSame() {
        add(phone);
        byte[] c1 = svc.loginOptions("b1", "1.1.1.1").challenge();
        PasskeyApi.LoginCommand ok = assertion("b1", c1);
        assertRejected(
                UserError.AUTH_PASSKEY_FAILED,
                () -> svc.login(new PasskeyApi.LoginCommand(
                        "b1",
                        ok.credentialId(),
                        new byte[32],
                        ok.clientDataJson(),
                        ok.authenticatorData(),
                        ok.signature())));
        byte[] c2 = svc.loginOptions("b1", "1.1.1.1").challenge();
        SoftAuthenticator.Assertion forged = new SoftAuthenticator(RP, ORIGIN).get(c2);
        assertRejected(
                UserError.AUTH_PASSKEY_FAILED,
                () -> svc.login(new PasskeyApi.LoginCommand(
                        "b1",
                        phone.credentialId,
                        rows.getFirst().userHandle(),
                        forged.clientDataJson(),
                        forged.authenticatorData(),
                        forged.signature())));
        byte[] c3 = svc.loginOptions("b1", "1.1.1.1").challenge();
        PasskeyApi.LoginCommand removed = assertion("b1", c3);
        rows.clear();
        assertRejected(UserError.AUTH_PASSKEY_FAILED, () -> svc.login(removed));
    }

    @Test
    void bannedAccountCannotSignIn() {
        add(phone);
        UserRow banned = user("BANNED");
        when(accounts.get(USER)).thenReturn(banned);
        doThrow(new BizException(UserError.AUTH_ACCOUNT_UNAVAILABLE))
                .when(accounts)
                .ensureCanLogin(banned);
        refusedWhen(UserError.AUTH_ACCOUNT_UNAVAILABLE, p -> {});
    }

    @Test
    void challengesAreLimitedPerIp() {
        when(limiter.withinLimit(eq("auth:passkey:ip:1.1.1.1"), eq(60), any())).thenReturn(false);
        assertRejected(CommonError.COMMON_RATE_LIMITED, () -> svc.loginOptions("b1", "1.1.1.1"));
    }

    // ---------- 站点配置 ----------

    @Test
    void closedWhenTheSiteDoesNotOfferItOrTheAddressCannotUseIt() {
        for (PasskeyService closed : List.of(
                service(ORIGIN, "password"),
                service("http://www.vsshop.test", "passkey"),
                service("https://www.vsmall.test", "passkey"),
                service("https://evilvsshop.test", "passkey"),
                service(ORIGIN + ",http://10.0.0.1:9010", "passkey"))) {
            assertThat(closed.available()).isFalse();
            assertThat(closed.list(USER).available()).isFalse();
            assertRejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> closed.loginOptions("b1", "1.1.1.1"));
            assertRejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> closed.sendCode(USER, "1.1.1.1", "d", null));
        }
        assertThat(svc.available()).isTrue();
    }

    /** 测试账号收不到短信，没法确认本人（cn-#157）：不提示开启，也不让点。 */
    @Test
    void testAccountsCannotTurnItOn() {
        UserRow u = user("NORMAL");
        u.phone = "+8614200000000";
        when(accounts.get(USER)).thenReturn(u);
        assertThat(svc.list(USER).available()).isFalse();
        assertRejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> svc.sendCode(USER, "1.1.1.1", "d", null));
    }

    @Test
    void accountsWithoutAPhoneCannotTurnItOn() {
        UserRow u = user("NORMAL");
        u.phone = null;
        when(accounts.get(USER)).thenReturn(u);
        assertThat(svc.list(USER).available()).isFalse();
        assertRejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> svc.sendCode(USER, "1.1.1.1", "d", null));
    }
}
