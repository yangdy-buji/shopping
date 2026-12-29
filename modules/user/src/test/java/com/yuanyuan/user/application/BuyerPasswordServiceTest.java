package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.BuyerPasswordApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.BuyerPasswordStore;
import com.yuanyuan.user.infrastructure.PasswordHasher;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserIdentityMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 手机号注册与密码登录（中国站 cn-#97）：短信只在注册、找回时发；失败不暴露账号是否存在；改密码登出其他设备。 */
class BuyerPasswordServiceTest {

    static final String PHONE = "+8613800138000";
    static final String GOOD = "x7k9m2p4";

    final OtpService otp = mock(OtpService.class);
    final UserAccounts accounts = mock(UserAccounts.class);
    final BuyerPasswordStore store = mock(BuyerPasswordStore.class);
    final PasswordHasher hasher = mock(PasswordHasher.class);
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class, RETURNS_DEEP_STUBS);
    final LoginSessions sessions = mock(LoginSessions.class);
    final RiskGate risk = mock(RiskGate.class);
    final PhonePrecheck precheck = mock(PhonePrecheck.class);
    BuyerPasswordService svc;

    @BeforeEach
    void setUp() {
        svc = service("password", "phone-otp", "wechat");
        when(limiter.withinLimit(anyString(), anyInt(), any())).thenReturn(true);
        when(limiter.redis().opsForValue().get(anyString())).thenReturn(null);
        when(hasher.hash(anyString())).thenReturn("new-hash");
        when(store.hashOf(anyLong())).thenReturn(Optional.empty());
        when(store.replace(anyLong(), any(), anyString(), anyString(), any())).thenReturn(true);
        when(store.touchLogin(anyLong(), anyString(), anyString(), any())).thenReturn(true);
    }

    BuyerPasswordService service(String... methods) {
        return new BuyerPasswordService(
                otp,
                accounts,
                store,
                hasher,
                limiter,
                sessions,
                risk,
                precheck,
                new LoginMethods(List.of(methods), true),
                Clock.fixed(Instant.parse("2026-12-23T00:00:00Z"), ZoneOffset.UTC));
    }

    static UserRow user(long id) {
        UserRow u = new UserRow();
        u.id = id;
        u.phone = PHONE;
        u.status = "NORMAL";
        return u;
    }

    static AuthApi.SendPhoneOtpCommand send() {
        return new AuthApi.SendPhoneOtpCommand(PHONE, "1.1.1.1", "dev", null);
    }

    static AuthApi.VerifyPhoneOtpCommand register(Boolean agreed) {
        return new AuthApi.VerifyPhoneOtpCommand(
                11L, PHONE, "123456", "t1", "p1", "1.1.1.1", "ua", null, agreed, "web");
    }

    static BuyerPasswordApi.PasswordLoginCommand login() {
        return new BuyerPasswordApi.PasswordLoginCommand(PHONE, GOOD, "1.1.1.1");
    }

    static void assertRejected(ErrorCode code, Runnable r) {
        assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code.code()));
    }

    // ---------- 注册 ----------

    /** 邀约内测（cn-#108）：没受邀的号码不发短信，注册也在消耗验证码之前拒绝。 */
    @Test
    void uninvitedPhonesGetNoSmsAndNoAccount() {
        when(accounts.findByPhone(PHONE)).thenReturn(null);
        org.mockito.Mockito.doThrow(new BizException(UserError.AUTH_INVITE_ONLY))
                .when(accounts)
                .requireSignUpOpen(PHONE);

        assertThatThrownBy(() ->
                        svc.sendRegisterOtp(new AuthApi.SendPhoneOtpCommand(PHONE, "1.2.3.4", "dev", null, false)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> svc.register(new AuthApi.VerifyPhoneOtpCommand(
                        1L, PHONE, "123456", "t", "p", "1.2.3.4", "ua", null, true, "web")))
                .isInstanceOf(BizException.class);

        org.mockito.Mockito.verifyNoInteractions(otp);
    }

    @Test
    void registrationSendsACodeOnlyToUnregisteredPhones() {
        when(otp.sendSms(PHONE, "REGISTER", "1.1.1.1", "dev", 0, null, false)).thenReturn(11L);
        assertThat(svc.sendRegisterOtp(send()).challengeId()).isEqualTo(11L);

        when(accounts.findByPhone(PHONE)).thenReturn(user(7));
        assertRejected(UserError.AUTH_PHONE_REGISTERED, () -> svc.sendRegisterOtp(send()));
        verify(otp).sendSms(any(), any(), any(), any(), anyLong(), any(), anyBoolean());
    }

    @Test
    void registrationVerifiesItsOwnCodeAndCreatesTheAccount() {
        when(accounts.registerByPhone(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(user(42));

        AuthApi.BuyerLoginResult r = svc.register(register(true));

        assertThat(r.userId()).isEqualTo(42L);
        assertThat(r.newlyRegistered()).isTrue();
        verify(otp).verifySms(11L, PHONE, "REGISTER", "123456");
    }

    @Test
    void registrationWithoutTheAgreementOrOfATakenPhoneKeepsTheCode() {
        assertRejected(UserError.AUTH_SIGNUP_AGREEMENT_REQUIRED, () -> svc.register(register(false)));
        when(accounts.findByPhone(PHONE)).thenReturn(user(7));
        assertRejected(UserError.AUTH_PHONE_REGISTERED, () -> svc.register(register(true)));
        verifyNoInteractions(otp);
    }

    // ---------- 密码登录 ----------

    @Test
    void theRightPasswordSignsInAndClearsTheFailures() {
        when(accounts.findByPhone(PHONE)).thenReturn(user(7));
        when(store.hashOf(7)).thenReturn(Optional.of("h"));
        when(hasher.matches(GOOD, "h")).thenReturn(true);

        assertThat(svc.login(login()).userId()).isEqualTo(7L);

        verify(store).touchLogin(eq(7L), eq("h"), eq("NORMAL"), any());
        verify(limiter).reset("auth:pwd:fail:" + OtpService.phoneHash(PHONE));
        verifyNoInteractions(otp);
    }

    @Test
    void unknownPhoneNoPasswordAndWrongPasswordLookTheSameAndAllCompareAHash() {
        assertRejected(UserError.AUTH_PHONE_LOGIN_FAILED, () -> svc.login(login()));

        when(accounts.findByPhone(PHONE)).thenReturn(user(7));
        // 没设密码时比对的是占位哈希：即使“匹配”也不能登录
        when(hasher.matches(GOOD, null)).thenReturn(true);
        assertRejected(UserError.AUTH_PHONE_LOGIN_FAILED, () -> svc.login(login()));

        when(store.hashOf(7)).thenReturn(Optional.of("h"));
        assertRejected(UserError.AUTH_PHONE_LOGIN_FAILED, () -> svc.login(login()));

        verify(hasher, org.mockito.Mockito.times(2)).matches(GOOD, null);
        verify(hasher).matches(GOOD, "h");
        verify(limiter, never()).reset(anyString());
    }

    @Test
    void afterFiveFailuresEachAttemptNeedsAHumanCheckThatDoesNotCountAsAnAttempt() {
        String key = "auth:pwd:fail:" + OtpService.phoneHash(PHONE);
        when(limiter.redis().opsForValue().get(key)).thenReturn("4");
        assertRejected(UserError.AUTH_PHONE_LOGIN_FAILED, () -> svc.login(login()));
        verify(risk, never()).requireHuman(any(), any());

        when(limiter.redis().opsForValue().get(key)).thenReturn("5");
        when(risk.requireHuman(null, "1.1.1.1")).thenThrow(new BizException(UserError.RISK_CHALLENGE_REQUIRED));
        assertRejected(UserError.RISK_CHALLENGE_REQUIRED, () -> svc.login(login()));
        verify(limiter).withinLimit(eq(key), eq(10), any());
    }

    @Test
    void theHumanCheckComesBeforeTellingWhetherThePhoneIsRegistered() {
        when(risk.requireHuman(null, "1.1.1.1")).thenThrow(new BizException(UserError.RISK_CHALLENGE_REQUIRED));
        assertRejected(UserError.RISK_CHALLENGE_REQUIRED, () -> svc.sendRegisterOtp(send()));
        assertRejected(UserError.RISK_CHALLENGE_REQUIRED, () -> svc.sendResetOtp(send()));
        verifyNoInteractions(accounts, otp);
    }

    /** 限次内先告知号码能不能用，不用拖完滑块才知道（cn-#155）。 */
    @Test
    void withinTheAllowanceAnUnusablePhoneIsToldBeforeTheHumanCheck() {
        org.mockito.Mockito.doAnswer(i -> {
                    i.<Runnable>getArgument(2).run();
                    return null;
                })
                .when(precheck)
                .run(eq(null), eq("1.1.1.1"), any());
        assertRejected(UserError.AUTH_PHONE_NOT_REGISTERED, () -> svc.sendResetOtp(send()));
        when(accounts.findByPhone(PHONE)).thenReturn(user(7));
        assertRejected(UserError.AUTH_PHONE_REGISTERED, () -> svc.sendRegisterOtp(send()));
        verifyNoInteractions(risk, otp);
    }

    @Test
    void tooManyFailuresLockThePasswordWithoutComparing() {
        when(limiter.withinLimit(startsWith("auth:pwd:fail:"), eq(10), any())).thenReturn(false);
        assertRejected(UserError.AUTH_PASSWORD_LOCKED, () -> svc.login(login()));

        when(limiter.withinLimit(startsWith("auth:pwd:fail:"), eq(10), any())).thenReturn(true);
        when(limiter.redis().opsForValue().get("auth:pwd:fail-ip:1.1.1.1")).thenReturn("50");
        assertRejected(CommonError.COMMON_RATE_LIMITED, () -> svc.login(login()));
        verifyNoInteractions(hasher);
    }

    @Test
    void aPasswordChangedDuringTheComparisonDoesNotSignIn() {
        when(accounts.findByPhone(PHONE)).thenReturn(user(7));
        when(store.hashOf(7)).thenReturn(Optional.of("h"));
        when(hasher.matches(GOOD, "h")).thenReturn(true);
        when(store.touchLogin(anyLong(), anyString(), anyString(), any())).thenReturn(false);
        assertRejected(UserError.AUTH_PHONE_LOGIN_FAILED, () -> svc.login(login()));
    }

    // ---------- 忘记密码 ----------

    @Test
    void resetSendsACodeOnlyToRegisteredPhones() {
        assertRejected(UserError.AUTH_PHONE_NOT_REGISTERED, () -> svc.sendResetOtp(send()));
        verifyNoInteractions(otp);

        when(accounts.findByPhone(PHONE)).thenReturn(user(7));
        when(otp.sendSms(PHONE, "RESET_PASSWORD", "1.1.1.1", "dev", 7, null, false))
                .thenReturn(12L);
        assertThat(svc.sendResetOtp(send()).challengeId()).isEqualTo(12L);
    }

    @Test
    void resetRejectsAWeakPasswordBeforeSpendingTheCodeThenSignsOtherDevicesOut() {
        when(accounts.findByPhone(PHONE)).thenReturn(user(7));
        assertRejected(
                UserError.AUTH_PASSWORD_RULES,
                () -> svc.reset(new BuyerPasswordApi.ResetPasswordCommand(12L, PHONE, "123456", "abc12345", 0)));
        verifyNoInteractions(otp);

        when(store.hashOf(7)).thenReturn(Optional.of("h"));
        svc.reset(new BuyerPasswordApi.ResetPasswordCommand(12L, PHONE, "123456", GOOD, 5));
        verify(otp).verifySms(12L, PHONE, "RESET_PASSWORD", "123456");
        verify(store).replace(eq(7L), eq("h"), eq("NORMAL"), eq("new-hash"), any());
        verify(sessions).revokeOthers("BUYER", 7L, 5L);
    }

    // ---------- 设置与修改 ----------

    @Test
    void theFirstPasswordNeedsARecentSignIn() {
        when(accounts.get(7)).thenReturn(user(7));
        assertRejected(
                UserError.AUTH_REAUTH_REQUIRED,
                () -> svc.setPassword(new BuyerPasswordApi.SetPasswordCommand(7, null, GOOD, false, 5)));

        svc.setPassword(new BuyerPasswordApi.SetPasswordCommand(7, null, GOOD, true, 5));
        verify(store).replace(eq(7L), eq(null), eq("NORMAL"), eq("new-hash"), any());
        verify(sessions).revokeOthers("BUYER", 7L, 5L);
    }

    @Test
    void changingThePasswordNeedsTheCurrentOneEvenAfterARecentSignIn() {
        when(accounts.get(7)).thenReturn(user(7));
        when(store.hashOf(7)).thenReturn(Optional.of("h"));
        assertRejected(
                UserError.AUTH_PASSWORD_INCORRECT,
                () -> svc.setPassword(new BuyerPasswordApi.SetPasswordCommand(7, "wrong", GOOD, true, 5)));
        verify(store, never()).replace(anyLong(), any(), any(), any(), any());

        when(hasher.matches("old", "h")).thenReturn(true);
        svc.setPassword(new BuyerPasswordApi.SetPasswordCommand(7, "old", GOOD, false, 5));
        verify(store).replace(eq(7L), eq("h"), eq("NORMAL"), eq("new-hash"), any());
    }

    @Test
    void statusTellsWhetherAPasswordIsSet() {
        when(accounts.get(7)).thenReturn(user(7));
        assertThat(svc.status(7)).isEqualTo(new BuyerPasswordApi.PasswordStatus(true, false));
        when(store.hashOf(7)).thenReturn(Optional.of("h"));
        assertThat(svc.status(7)).isEqualTo(new BuyerPasswordApi.PasswordStatus(true, true));
        assertThat(service("email-otp").status(7)).isEqualTo(new BuyerPasswordApi.PasswordStatus(false, false));
    }

    // ---------- 站点没开放 / 短信登录不再注册 ----------

    @Test
    void sitesWithoutPasswordSignInRefuseEveryEntry() {
        BuyerPasswordService us = service("email-otp", "google");
        assertRejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> us.sendRegisterOtp(send()));
        assertRejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> us.register(register(true)));
        assertRejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> us.login(login()));
        assertRejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> us.sendResetOtp(send()));
        verifyNoInteractions(otp, store);
    }

    @Test
    void smsSignInNoLongerRegistersButWechatBindingStillGetsACode() {
        AuthService auth = new AuthService(
                otp,
                accounts,
                mock(UserIdentityMapper.class),
                sessions,
                mock(AdminCredentials.class),
                mock(BreakGlassPolicy.class),
                null,
                null,
                risk,
                precheck,
                new LoginMethods(List.of("password", "phone-otp", "wechat"), true),
                Clock.systemUTC());
        assertRejected(UserError.AUTH_PHONE_NOT_REGISTERED, () -> auth.sendPhoneOtp(send()));
        assertRejected(UserError.AUTH_PHONE_NOT_REGISTERED, () -> auth.verifyPhoneOtp(register(true)));
        verifyNoInteractions(otp);

        when(otp.sendSms(PHONE, "LOGIN", "1.1.1.1", "dev", 0, null, false)).thenReturn(13L);
        assertThat(auth.sendPhoneOtp(new AuthApi.SendPhoneOtpCommand(PHONE, "1.1.1.1", "dev", null, true))
                        .challengeId())
                .isEqualTo(13L);
    }

    @Test
    void commandsNeverPrintPhonesOrPasswords() {
        assertThat(login().toString()).doesNotContain("138").doesNotContain(GOOD);
        assertThat(new BuyerPasswordApi.ResetPasswordCommand(1, PHONE, "123456", GOOD, 0).toString())
                .doesNotContain("138")
                .doesNotContain(GOOD)
                .doesNotContain("123456");
        assertThat(new BuyerPasswordApi.SetPasswordCommand(7, "old-secret", GOOD, true, 5).toString())
                .doesNotContain("old-secret")
                .doesNotContain(GOOD);
    }
}
