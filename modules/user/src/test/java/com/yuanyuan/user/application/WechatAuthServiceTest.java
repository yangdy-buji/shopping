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
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.BuyerPasswordApi;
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
    final BuyerPasswordApi passwords = mock(BuyerPasswordApi.class);
    final RiskGate risk = mock(RiskGate.class);
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class, RETURNS_DEEP_STUBS);
    final LoginMethods methods = new LoginMethods(List.of("phone-otp", "wechat"));
    WechatAuthService svc;

    @BeforeEach
    void setUp() {
        svc = new WechatAuthService(accounts, otp, passwords, risk, limiter, methods);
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
                new WechatAuthService(accounts, otp, passwords, risk, limiter, new LoginMethods(List.of("email-otp")));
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

    /** 小程序密码登录（cn-#156）：只读令牌里的 openid，令牌不作废、不绑定；别的 AppID 的令牌或过期的拒绝。 */
    @Test
    void pendingOpenidReadsTheTokenWithoutBinding() {
        when(limiter.redis().opsForValue().get(anyString())).thenReturn("miniprogram|wxAPP|oOPEN|uUNION");

        assertThat(svc.pendingOpenid("TOKEN", "wxAPP")).isEqualTo("oOPEN");
        assertThatThrownBy(() -> svc.pendingOpenid("TOKEN", "wxOTHER"))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(UserError.AUTH_SOCIAL_BIND_EXPIRED.code()));
        assertThatThrownBy(() -> svc.pendingOpenid(" ", "wxAPP")).isInstanceOf(BizException.class);
        verify(limiter.redis(), never()).delete(anyString());
        verify(accounts, never()).linkOpenid(anyLong(), any(), any(), any());
    }

    static WechatAuthApi.WechatBindPhoneCommand bindWithAgreement(Boolean accepted) {
        return new WechatAuthApi.WechatBindPhoneCommand(
                "TOKEN", PHONE, true, null, null, "t1", "p1", "1.1.1.1", "ua", null, accepted, "miniprogram");
    }

    /** 中国站（cn-#63）：新注册须勾选协议与年满十四周岁，未勾选在风控与验证码之前拒绝。 */
    @Test
    void newAccountNeedsTheSignUpAgreementWhenTheSiteRequiresIt() {
        WechatAuthService cn = new WechatAuthService(
                accounts, otp, passwords, risk, limiter, new LoginMethods(List.of("phone-otp", "wechat"), true));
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
                accounts, otp, passwords, risk, limiter, new LoginMethods(List.of("phone-otp", "wechat"), true));
        when(limiter.redis().opsForValue().get(anyString())).thenReturn("miniprogram|wxAPP|oOPEN|");
        when(accounts.findByPhone(PHONE)).thenReturn(user(5));

        assertThat(cn.bindPhone(bindWithAgreement(null)).userId()).isEqualTo(5L);
    }

    /** 网站扫码（cn-#129）：已有账号用密码确认，不发短信、不注册；密码不对时不绑定，令牌留着可再试。 */
    @Test
    void passwordProofLinksTheScannedWechatToTheExistingAccount() {
        when(limiter.redis().opsForValue().get(anyString())).thenReturn("web|wxWEB|oWEB|uUNION");
        var cmd = new WechatAuthApi.WechatBindPasswordCommand("TOKEN", PHONE, "x7k9m2p4", "1.1.1.1", null);
        when(passwords.login(any())).thenThrow(new BizException(UserError.AUTH_PHONE_LOGIN_FAILED));
        assertThatThrownBy(() -> svc.bindByPassword(cmd)).isInstanceOf(BizException.class);
        verify(accounts, never()).linkOpenid(anyLong(), any(), any(), any());
        verify(limiter.redis(), never()).delete(anyString());

        org.mockito.Mockito.reset(passwords);
        when(passwords.login(any())).thenReturn(new AuthApi.BuyerLoginResult(5L, "买家", false));
        assertThat(svc.bindByPassword(cmd).userId()).isEqualTo(5L);
        verify(accounts).bindIdentity(5L, UserAccounts.PROVIDER_WECHAT, "uUNION");
        verify(accounts).linkOpenid(5L, "web", "wxWEB", "oWEB");
        verify(otp, never()).verifySms(anyLong(), any(), any(), any());
        verify(limiter.redis()).delete(anyString());
    }

    /** 账户页绑定（cn-#129）：记 unionid 与网站的 openid；微信属于别的账号时拒绝；没有 unionid 不绑。 */
    @Test
    void linkingFromTheAccountPage() {
        when(accounts.get(7L)).thenReturn(user(7));
        var web = new WechatAuthApi.WechatLoginCommand("web", "wxWEB", "oWEB", "uUNION", "1.1.1.1", "ua");
        svc.link(7L, web);
        verify(accounts).bindIdentity(7L, UserAccounts.PROVIDER_WECHAT, "uUNION");
        verify(accounts).linkOpenid(7L, "web", "wxWEB", "oWEB");

        when(accounts.userByIdentity(UserAccounts.PROVIDER_WECHAT, "uUNION")).thenReturn(8L);
        assertThatThrownBy(() -> svc.link(7L, web))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(UserError.AUTH_WECHAT_ALREADY_BOUND.code()));
        assertThatThrownBy(() -> svc.link(
                        7L, new WechatAuthApi.WechatLoginCommand("web", "wxWEB", "oWEB", null, "1.1.1.1", "ua")))
                .isInstanceOf(BizException.class);
    }

    @Test
    void bindTtlIsTenMinutes() {
        assertThat(WechatAuthService.BIND_TTL).isEqualTo(Duration.ofMinutes(10));
    }
}
