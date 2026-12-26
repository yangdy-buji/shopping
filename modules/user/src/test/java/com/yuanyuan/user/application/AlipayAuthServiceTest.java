package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.AlipayAuthApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.BuyerPasswordApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserIdentityRow;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

/** 支付宝登录（中国站 cn-#122）：已绑定的直接登录；新用户先绑手机号；手机号已有账号则合并；冲突拒绝、不替换。 */
class AlipayAuthServiceTest {

    static final String PHONE = "+8613800138000";
    static final String OPEN_ID = "074a1CcTG1LelxKe4xQC0zgNdId0nxi95b5lsNpazWYoCo5";

    final UserAccounts accounts = mock(UserAccounts.class);
    final OtpService otp = mock(OtpService.class);
    final BuyerPasswordApi passwords = mock(BuyerPasswordApi.class);
    final RiskGate risk = mock(RiskGate.class);
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class, RETURNS_DEEP_STUBS);
    AlipayAuthService svc;

    @BeforeEach
    void setUp() {
        svc = new AlipayAuthService(
                accounts,
                otp,
                passwords,
                risk,
                limiter,
                new LoginMethods(List.of("password", "phone-otp", "alipay"), true));
        // Mockito 对 Long 返回 0，查不到账号要显式返回 null
        when(accounts.userByIdentity(anyString(), anyString())).thenReturn(null);
    }

    private void tokenHolds(String subject) {
        when(limiter.redis().opsForValue().get(anyString())).thenReturn(subject);
    }

    private static UserIdentityRow identity(String subject) {
        UserIdentityRow r = new UserIdentityRow();
        r.providerSubject = subject;
        return r;
    }

    private static AlipayAuthApi.AlipayBindPhoneCommand bySms(Boolean agreed) {
        return new AlipayAuthApi.AlipayBindPhoneCommand(
                "TOKEN", PHONE, 31L, "123456", null, "t1", "p1", "1.1.1.1", "ua", null, agreed, "web");
    }

    private static AlipayAuthApi.AlipayBindPhoneCommand byPassword() {
        return new AlipayAuthApi.AlipayBindPhoneCommand(
                "TOKEN", PHONE, null, null, "secret123", "t1", "p1", "1.1.1.1", "ua", "human", null, "web");
    }

    private static void rejected(UserError code, ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code.code()));
    }

    @Test
    void linkedAlipayUserLogsInWithoutASmsCode() {
        when(accounts.userByIdentity(UserAccounts.PROVIDER_ALIPAY, OPEN_ID)).thenReturn(7L);
        when(accounts.get(7L)).thenReturn(WechatAuthServiceTest.user(7));

        AlipayAuthApi.AlipayLoginResult r = svc.login(OPEN_ID);

        assertThat(r.status()).isEqualTo(AlipayAuthApi.LOGGED_IN);
        assertThat(r.login().userId()).isEqualTo(7L);
        assertThat(r.bindToken()).isNull();
        verify(accounts).ensureCanLogin(any());
        verify(accounts).markLogin(any(), eq(false));
    }

    @Test
    void unknownAlipayUserGetsABindTokenInsteadOfAnAccount() {
        AlipayAuthApi.AlipayLoginResult r = svc.login(OPEN_ID);

        assertThat(r.status()).isEqualTo(AlipayAuthApi.PHONE_REQUIRED);
        assertThat(r.login()).isNull();
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(limiter.redis().opsForValue()).set(key.capture(), eq(OPEN_ID), eq(AlipayAuthService.BIND_TTL));
        assertThat(key.getValue()).startsWith("auth:alipay-bind:").doesNotContain(r.bindToken());
        verify(accounts, never()).registerByPhone(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void newPhoneRegistersAnAlipaySourcedAccountOnlyWithTheAgreement() {
        tokenHolds(OPEN_ID);
        rejected(UserError.AUTH_SIGNUP_AGREEMENT_REQUIRED, () -> svc.bindPhone(bySms(null)));
        verify(otp, never()).verifySms(anyLong(), any(), any(), any());

        when(accounts.registerByPhone(eq(PHONE), eq(UserAccounts.SOURCE_ALIPAY), any(), any(), any(), any(), any()))
                .thenReturn(WechatAuthServiceTest.user(9));
        AuthApi.BuyerLoginResult r = svc.bindPhone(bySms(true));

        assertThat(r.userId()).isEqualTo(9L);
        assertThat(r.newlyRegistered()).isTrue();
        verify(otp).verifySms(31L, PHONE, AuthService.PURPOSE_LOGIN, "123456");
        verify(risk).require(any(), any());
        verify(accounts).bindIdentity(9L, UserAccounts.PROVIDER_ALIPAY, OPEN_ID);
        verify(limiter.redis()).delete(anyString());
    }

    /** 邀约内测（cn-#108）名单外的手机号不能借支付宝注册，也不消耗验证码。 */
    @Test
    void uninvitedPhoneCannotSignUpThroughAlipay() {
        tokenHolds(OPEN_ID);
        doThrow(new BizException(UserError.AUTH_INVITE_ONLY)).when(accounts).requireSignUpOpen(PHONE);

        rejected(UserError.AUTH_INVITE_ONLY, () -> svc.bindPhone(bySms(true)));

        verify(otp, never()).verifySms(anyLong(), any(), any(), any());
        verify(accounts, never()).registerByPhone(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void smsCodeMergesIntoTheExistingAccount() {
        tokenHolds(OPEN_ID);
        when(accounts.findByPhone(PHONE)).thenReturn(WechatAuthServiceTest.user(5));

        AuthApi.BuyerLoginResult r = svc.bindPhone(bySms(null));

        assertThat(r.userId()).isEqualTo(5L);
        assertThat(r.newlyRegistered()).isFalse();
        verify(accounts).bindIdentity(5L, UserAccounts.PROVIDER_ALIPAY, OPEN_ID);
        verify(accounts, never()).registerByPhone(any(), any(), any(), any(), any(), any(), any());
        verify(risk, never()).require(any(), any());
    }

    @Test
    void passwordConfirmsAnExistingAccountWithoutSms() {
        tokenHolds(OPEN_ID);
        when(passwords.login(new BuyerPasswordApi.PasswordLoginCommand(PHONE, "secret123", "1.1.1.1", "human")))
                .thenReturn(new AuthApi.BuyerLoginResult(5L, "138****8000", false));

        assertThat(svc.bindPhone(byPassword()).userId()).isEqualTo(5L);

        verify(accounts).bindIdentity(5L, UserAccounts.PROVIDER_ALIPAY, OPEN_ID);
        verify(otp, never()).verifySms(anyLong(), any(), any(), any());
    }

    @Test
    void wrongPasswordOrCodeBindsNothingAndKeepsTheToken() {
        tokenHolds(OPEN_ID);
        when(passwords.login(any())).thenThrow(new BizException(UserError.AUTH_PHONE_LOGIN_FAILED));
        rejected(UserError.AUTH_PHONE_LOGIN_FAILED, () -> svc.bindPhone(byPassword()));

        when(accounts.findByPhone(PHONE)).thenReturn(WechatAuthServiceTest.user(5));
        doThrow(new BizException(UserError.AUTH_OTP_INVALID)).when(otp).verifySms(anyLong(), any(), any(), any());
        rejected(UserError.AUTH_OTP_INVALID, () -> svc.bindPhone(bySms(true)));

        verify(accounts, never()).bindIdentity(anyLong(), any(), any());
        verify(limiter.redis(), never()).delete(anyString());
    }

    @Test
    void accountLinkedToAnotherAlipayIsNotReplaced() {
        tokenHolds(OPEN_ID);
        when(accounts.findByPhone(PHONE)).thenReturn(WechatAuthServiceTest.user(5));
        when(accounts.identityOf(5L, UserAccounts.PROVIDER_ALIPAY)).thenReturn(identity("OTHER"));

        rejected(UserError.AUTH_ALIPAY_ALREADY_BOUND, () -> svc.bindPhone(bySms(true)));
        verify(accounts, never()).bindIdentity(anyLong(), any(), any());
    }

    @Test
    void expiredBindTokenIsRejected() {
        tokenHolds(null);
        rejected(UserError.AUTH_SOCIAL_BIND_EXPIRED, () -> svc.bindPhone(bySms(true)));
    }

    @Test
    void linkingIsIdempotentAndRefusesAnAlipayOwnedBySomeoneElse() {
        svc.link(5L, OPEN_ID);
        verify(accounts).bindIdentity(5L, UserAccounts.PROVIDER_ALIPAY, OPEN_ID);

        when(accounts.identityOf(6L, UserAccounts.PROVIDER_ALIPAY)).thenReturn(identity(OPEN_ID));
        svc.link(6L, OPEN_ID);
        verify(accounts, never()).bindIdentity(eq(6L), any(), any());

        when(accounts.userByIdentity(UserAccounts.PROVIDER_ALIPAY, OPEN_ID)).thenReturn(5L);
        rejected(UserError.AUTH_ALIPAY_ALREADY_BOUND, () -> svc.link(8L, OPEN_ID));
        verify(accounts, never()).bindIdentity(eq(8L), any(), any());
    }

    @Test
    void concurrentLinkingOfTheSameAlipayIsAConflict() {
        doThrow(new DuplicateKeyException("uk_provider_subject"))
                .when(accounts)
                .bindIdentity(5L, UserAccounts.PROVIDER_ALIPAY, OPEN_ID);
        rejected(UserError.AUTH_ALIPAY_ALREADY_BOUND, () -> svc.link(5L, OPEN_ID));
    }

    @Test
    void refusedWhenTheSiteDoesNotOfferIt() {
        AlipayAuthService us =
                new AlipayAuthService(accounts, otp, passwords, risk, limiter, new LoginMethods(List.of("email-otp")));
        rejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> us.login(OPEN_ID));
        rejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> us.bindPhone(bySms(true)));
        rejected(UserError.AUTH_LOGIN_METHOD_DISABLED, () -> us.link(5L, OPEN_ID));
    }
}
