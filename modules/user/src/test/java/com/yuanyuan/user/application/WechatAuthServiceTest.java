package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.api.WechatAuthApi;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import com.yuanyuan.user.infrastructure.UserIdentityRow;
import com.yuanyuan.user.infrastructure.UserRow;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 微信登录（中国站 cn-#28）：unionid 优先、openid 兜底；新用户先绑手机号；手机号已有账号则合并；不同 unionid 拒绝。 */
class WechatAuthServiceTest {

    static final String PHONE = "+8613800138000";

    final UserAccounts accounts = mock(UserAccounts.class);
    final OtpService otp = mock(OtpService.class);
    final RiskGate risk = mock(RiskGate.class);
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class, RETURNS_DEEP_STUBS);
    final LoginMethods methods = new LoginMethods(List.of("phone-otp", "wechat"));
    WechatAuthService svc;

    @BeforeEach
    void setUp() {
        svc = new WechatAuthService(accounts, otp, risk, limiter, methods);
        // Mockito 对 Long 返回 0，查不到账号要显式返回 null
        when(accounts.userByIdentity(anyString(), anyString())).thenReturn(null);
        when(accounts.userByOpenid(anyString(), anyString())).thenReturn(null);
    }

    static UserRow user(long id) {
        UserRow u = new UserRow();
        u.id = id;
        u.phone = PHONE;
        u.accountStatus = "ACTIVE";
        return u;
    }

    static WechatAuthApi.WechatLoginCommand login(String unionid) {
        return new WechatAuthApi.WechatLoginCommand("miniprogram", "wxAPP", "oOPEN", unionid, "1.1.1.1", "ua");
    }

    static WechatAuthApi.WechatBindPhoneCommand bind(boolean verified, Long challengeId) {
        return new WechatAuthApi.WechatBindPhoneCommand(
                "TOKEN", PHONE, verified, challengeId, verified ? null : "123456", "t1", "p1", "1.1.1.1", "ua", null);
    }

    @Test
    void knownOpenidLogsInAndRecordsTheUnionid() {
        when(accounts.userByOpenid("wxAPP", "oOPEN")).thenReturn(7L);
        when(accounts.get(7L)).thenReturn(user(7));

        WechatAuthApi.WechatLoginResult r = svc.login(login("uUNION"));

        assertThat(r.status()).isEqualTo(WechatAuthApi.LOGGED_IN);
        assertThat(r.login().userId()).isEqualTo(7L);
        assertThat(r.bindToken()).isNull();
        verify(accounts).bindIdentity(7L, UserAccounts.PROVIDER_WECHAT, "uUNION");
        verify(accounts).linkOpenid(7L, "miniprogram", "wxAPP", "oOPEN");
        verify(accounts).markLogin(any(), eq(false));
    }

    @Test
    void unionidFindsTheAccountFromAnotherWechatApp() {
        when(accounts.userByIdentity(UserAccounts.PROVIDER_WECHAT, "uUNION")).thenReturn(7L);
        when(accounts.get(7L)).thenReturn(user(7));
        UserIdentityRow mine = new UserIdentityRow();
        mine.providerSubject = "uUNION";
        when(accounts.identityOf(7L, UserAccounts.PROVIDER_WECHAT)).thenReturn(mine);

        WechatAuthApi.WechatLoginResult r = svc.login(login("uUNION"));

        assertThat(r.status()).isEqualTo(WechatAuthApi.LOGGED_IN);
        verify(accounts, never()).userByOpenid(anyString(), anyString());
        verify(accounts, never()).bindIdentity(anyLong(), anyString(), anyString());
        verify(accounts).linkOpenid(7L, "miniprogram", "wxAPP", "oOPEN");
    }

    @Test
    void unknownWechatUserGetsABindTokenInsteadOfAnAccount() {
        WechatAuthApi.WechatLoginResult r = svc.login(login(null));

        assertThat(r.status()).isEqualTo(WechatAuthApi.PHONE_REQUIRED);
        assertThat(r.login()).isNull();
        assertThat(r.bindToken()).isNotBlank();
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(limiter.redis().opsForValue())
                .set(key.capture(), eq("miniprogram|wxAPP|oOPEN|"), eq(WechatAuthService.BIND_TTL));
        assertThat(key.getValue()).startsWith("auth:wechat-bind:").doesNotContain(r.bindToken());
        verify(accounts, never()).registerByPhone(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void accountWithADifferentUnionidIsRejected() {
        when(accounts.userByOpenid("wxAPP", "oOPEN")).thenReturn(7L);
        when(accounts.get(7L)).thenReturn(user(7));
        UserIdentityRow mine = new UserIdentityRow();
        mine.providerSubject = "uOTHER";
        when(accounts.identityOf(7L, UserAccounts.PROVIDER_WECHAT)).thenReturn(mine);

        assertThatThrownBy(() -> svc.login(login("uUNION")))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(UserError.AUTH_WECHAT_ALREADY_BOUND.code()));
        verify(accounts, never()).linkOpenid(anyLong(), any(), any(), any());
    }

    @Test
    void wechatLoginIsRejectedWhenTheSiteDoesNotOfferIt() {
        WechatAuthService us =
                new WechatAuthService(accounts, otp, risk, limiter, new LoginMethods(List.of("email-otp")));
        assertThatThrownBy(() -> us.login(login(null))).isInstanceOf(BizException.class);
        verify(accounts, never()).userByOpenid(anyString(), anyString());
    }

    @Test
    void verifiedPhoneFromWechatRegistersAWechatSourcedAccount() {
        when(limiter.redis().opsForValue().get(anyString())).thenReturn("miniprogram|wxAPP|oOPEN|uUNION");
        when(accounts.registerByPhone(eq(PHONE), eq(UserAccounts.SOURCE_WECHAT), any(), any(), any(), any(), any()))
                .thenReturn(user(9));

        var r = svc.bindPhone(bind(true, null));

        assertThat(r.userId()).isEqualTo(9L);
        assertThat(r.newlyRegistered()).isTrue();
        verify(risk).require(any(), any());
        verify(otp, never()).verifySms(anyLong(), any(), any(), any());
        verify(accounts).bindIdentity(9L, UserAccounts.PROVIDER_WECHAT, "uUNION");
        verify(accounts).linkOpenid(9L, "miniprogram", "wxAPP", "oOPEN");
        verify(limiter.redis()).delete(anyString());
    }

    @Test
    void typedPhoneIsVerifiedBySmsAndMergesIntoTheExistingAccount() {
        when(limiter.redis().opsForValue().get(anyString())).thenReturn("h5|wxH5|oH5|");
        when(accounts.findByPhone(PHONE)).thenReturn(user(5));

        var r = svc.bindPhone(bind(false, 31L));

        assertThat(r.userId()).isEqualTo(5L);
        assertThat(r.newlyRegistered()).isFalse();
        verify(otp).verifySms(31L, PHONE, AuthService.PURPOSE_LOGIN, "123456");
        verify(risk, never()).require(any(), any());
        verify(accounts).linkOpenid(5L, "h5", "wxH5", "oH5");
        verify(accounts, never()).registerByPhone(any(), any(), any(), any(), any(), any(), any());
        verify(accounts).markLogin(any(), eq(false));
    }

    @Test
    void typedPhoneWithoutAChallengeIsRejected() {
        when(limiter.redis().opsForValue().get(anyString())).thenReturn("h5|wxH5|oH5|");
        when(accounts.findByPhone(PHONE)).thenReturn(user(5));
        assertThatThrownBy(() -> svc.bindPhone(bind(false, null))).isInstanceOf(BizException.class);
        verify(accounts, never()).linkOpenid(anyLong(), any(), any(), any());
    }

    @Test
    void expiredBindTokenIsRejected() {
        assertThatThrownBy(() -> svc.bindPhone(bind(true, null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(UserError.AUTH_SOCIAL_BIND_EXPIRED.code()));
    }

    /** 微信支付付款人（cn-#31）：按用户与 AppID 查 openid；没配 AppID 不查。 */
    @Test
    void openidOfLooksUpByUserAndAppId() {
        when(accounts.openidOf(7L, "wxAPP")).thenReturn("oOPEN");

        assertThat(svc.openidOf(7L, "wxAPP")).contains("oOPEN");
        assertThat(svc.openidOf(7L, "wxOTHER")).isEmpty();
        assertThat(svc.openidOf(7L, " ")).isEmpty();
        assertThat(svc.openidOf(7L, null)).isEmpty();
    }

    static WechatAuthApi.WechatBindPhoneCommand bindWithAgreement(Boolean accepted) {
        return new WechatAuthApi.WechatBindPhoneCommand(
                "TOKEN", PHONE, true, null, null, "t1", "p1", "1.1.1.1", "ua", null, accepted, "miniprogram");
    }

    /** 中国站（cn-#63）：新注册须勾选协议与年满十四周岁，未勾选在风控与验证码之前拒绝。 */
    @Test
    void newAccountNeedsTheSignUpAgreementWhenTheSiteRequiresIt() {
        WechatAuthService cn = new WechatAuthService(
                accounts, otp, risk, limiter, new LoginMethods(List.of("phone-otp", "wechat"), true));
        when(limiter.redis().opsForValue().get(anyString())).thenReturn("miniprogram|wxAPP|oOPEN|uUNION");

        assertThatThrownBy(() -> cn.bindPhone(bindWithAgreement(null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(UserError.AUTH_SIGNUP_AGREEMENT_REQUIRED.code()));
        assertThatThrownBy(() -> cn.bindPhone(bindWithAgreement(false))).isInstanceOf(BizException.class);
        verify(risk, never()).require(any(), any());
        verify(accounts, never()).registerByPhone(any(), any(), any(), any(), any(), any(), any());

        when(accounts.registerByPhone(eq(PHONE), eq(UserAccounts.SOURCE_WECHAT), any(), any(), any(), any(), any()))
                .thenReturn(user(9));
        cn.bindPhone(bindWithAgreement(true));
        verify(accounts)
                .registerByPhone(
                        eq(PHONE),
                        eq(UserAccounts.SOURCE_WECHAT),
                        any(),
                        any(),
                        any(),
                        any(),
                        eq(new UserAccounts.SignUpAgreement(true, "miniprogram")));
    }

    /** 已有账号的手机号登录不需要勾选（只约束新注册）。 */
    @Test
    void existingAccountLogsInWithoutTheAgreement() {
        WechatAuthService cn = new WechatAuthService(
                accounts, otp, risk, limiter, new LoginMethods(List.of("phone-otp", "wechat"), true));
        when(limiter.redis().opsForValue().get(anyString())).thenReturn("miniprogram|wxAPP|oOPEN|");
        when(accounts.findByPhone(PHONE)).thenReturn(user(5));

        assertThat(cn.bindPhone(bindWithAgreement(null)).userId()).isEqualTo(5L);
    }

    @Test
    void bindTtlIsTenMinutes() {
        assertThat(WechatAuthService.BIND_TTL).isEqualTo(Duration.ofMinutes(10));
    }
}
