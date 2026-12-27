package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.api.WechatAuthApi;
import com.yuanyuan.web.buyer.site.PublicRateLimiter;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.RestClient;

/** 微信扫码登录的跳转与回调（cn-#129）：只认发起授权的浏览器；账户页绑定只绑到发起的账号，不切换登录。 */
class WechatWebLoginControllerTest {

    static final Instant NOW = Instant.parse("2026-12-25T18:30:00Z");

    final WechatWebLoginClient wechat = mock(WechatWebLoginClient.class);
    final WechatAuthApi wechatAuth = mock(WechatAuthApi.class);
    final AuthApi auth = mock(AuthApi.class);
    final OidcStateStore states = mock(OidcStateStore.class);
    final BuyerAuthController login = mock(BuyerAuthController.class);
    final WechatWebLoginController controller = new WechatWebLoginController(
            wechat,
            new WechatWebLogin(auth, wechat),
            wechatAuth,
            new OidcClient(RestClient.create(), Clock.systemUTC()),
            states,
            login,
            "https://vsshop.test",
            new OidcBrowserBinding(true),
            mock(PublicRateLimiter.class),
            Clock.fixed(NOW, ZoneOffset.UTC));

    final MockHttpServletRequest http = new MockHttpServletRequest();
    final MockHttpServletResponse res = new MockHttpServletResponse();

    @BeforeEach
    void setUp() {
        when(auth.loginMethods()).thenReturn(List.of("password", "wechat"));
        when(wechat.usable()).thenReturn(true);
        when(wechat.authorizationUrl(anyString(), anyString())).thenReturn("https://wechat.test/authorize");
        when(wechat.exchange("CODE")).thenReturn(new WechatClient.Identity("OPENID", "UNION"));
        when(wechat.appId()).thenReturn("wxWEB");
    }

    private void returnsFromWechat(String kind, String next) {
        when(states.take("ST")).thenReturn(new OidcClient.Pending(kind, "ST", "n", "v", next));
        http.setCookies(new Cookie(OidcBrowserBinding.WECHAT_WEB_COOKIE, OidcBrowserBinding.value("ST")));
    }

    private static WechatAuthApi.WechatLoginCommand scanned() {
        return new WechatAuthApi.WechatLoginCommand("web", "wxWEB", "OPENID", "UNION", "127.0.0.1", null);
    }

    private void signedIn(long accountId, Duration ago) {
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(
                                SessionPrincipal.BUYER,
                                accountId,
                                null,
                                "买家",
                                Set.of(),
                                NOW.minus(ago),
                                NOW.plus(Duration.ofDays(1)),
                                1L));
    }

    @Test
    void authorizeRedirectsToWechatAndBindsTheBrowser() throws Exception {
        controller.authorize("//evil.test", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("https://wechat.test/authorize");
        assertThat(res.getHeader("Set-Cookie")).startsWith(OidcBrowserBinding.WECHAT_WEB_COOKIE + "=");
        org.mockito.ArgumentCaptor<OidcClient.Pending> saved =
                org.mockito.ArgumentCaptor.forClass(OidcClient.Pending.class);
        verify(states).save(saved.capture());
        assertThat(saved.getValue().next()).isEqualTo("/");
        verify(wechat)
                .authorizationUrl(
                        "https://vsshop.test/api/buyer/v1/auth/wechat/web/callback",
                        saved.getValue().state());
    }

    @Test
    void unavailableWhenNotConfiguredOrNotOffered() {
        when(wechat.usable()).thenReturn(false);
        assertThatThrownBy(() -> controller.authorize(null, http, res)).isInstanceOf(BizException.class);
        when(wechat.usable()).thenReturn(true);
        when(auth.loginMethods()).thenReturn(List.of("password"));
        assertThatThrownBy(() -> controller.authorize(null, http, res)).isInstanceOf(BizException.class);
        verify(states, never()).save(any());
    }

    @Test
    void linkedUserIsSignedInAndSentBack() throws Exception {
        returnsFromWechat("wechat-web", "/cart");
        AuthApi.BuyerLoginResult r = new AuthApi.BuyerLoginResult(7L, "买家", false);
        when(wechatAuth.login(any())).thenReturn(new WechatAuthApi.WechatLoginResult("LOGGED_IN", r, null));

        controller.callback("CODE", "ST", http, res);

        verify(login).establish(r, http, res);
        assertThat(res.getRedirectedUrl()).isEqualTo("/cart");
    }

    @Test
    void firstTimeUserGoesToThePhonePageWithTheTokenKeptInTheSession() throws Exception {
        returnsFromWechat("wechat-web", "/cart");
        when(wechatAuth.login(any()))
                .thenReturn(new WechatAuthApi.WechatLoginResult("PHONE_REQUIRED", null, "BINDTOKEN"));

        controller.callback("CODE", "ST", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("/login?wechat=bind&next=%2Fcart");
        assertThat(http.getSession().getAttribute(WechatLoginController.BIND_ATTR))
                .isEqualTo("BINDTOKEN");
        verify(login, never()).establish(any(), any(), any());
    }

    /** 登录 CSRF：别人的 code + state 链接在这个浏览器里打开无效。 */
    @Test
    void callbackFromAnotherBrowserIsRejected() throws Exception {
        returnsFromWechat("wechat-web", "/");
        http.setCookies(new Cookie(OidcBrowserBinding.WECHAT_WEB_COOKIE, "other"));

        controller.callback("CODE", "ST", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("/login?wechat=error");
        verify(wechat, never()).exchange(any());
    }

    @Test
    void cancelledOrFailedAuthorizationReturnsToTheLoginPage() throws Exception {
        returnsFromWechat("wechat-web", "/cart");
        controller.callback(null, "ST", http, res);
        assertThat(res.getRedirectedUrl()).isEqualTo("/login?wechat=cancelled&next=%2Fcart");

        MockHttpServletResponse second = new MockHttpServletResponse();
        when(wechat.exchange("BAD")).thenThrow(new WechatClient.WechatException(40029));
        controller.callback("BAD", "ST", http, second);
        assertThat(second.getRedirectedUrl()).isEqualTo("/login?wechat=error&next=%2Fcart");

        // 没有 unionid 认不出小程序里的同一个微信，不建半截绑定
        MockHttpServletResponse third = new MockHttpServletResponse();
        when(wechat.exchange("NOUNION")).thenReturn(new WechatClient.Identity("OPENID", null));
        controller.callback("NOUNION", "ST", http, third);
        assertThat(third.getRedirectedUrl()).isEqualTo("/login?wechat=error&next=%2Fcart");
        verify(wechatAuth, never()).login(any());
    }

    @Test
    void linkingNeedsARecentSignIn() throws Exception {
        controller.link(http, res);
        assertThat(res.getRedirectedUrl()).isEqualTo("/login?next=%2Faccount");

        signedIn(5, Duration.ofHours(2));
        MockHttpServletResponse stale = new MockHttpServletResponse();
        controller.link(http, stale);
        assertThat(stale.getRedirectedUrl()).isEqualTo("/login?reauth=1&next=%2Faccount");

        signedIn(5, Duration.ofMinutes(1));
        MockHttpServletResponse fresh = new MockHttpServletResponse();
        controller.link(http, fresh);
        assertThat(fresh.getRedirectedUrl()).isEqualTo("https://wechat.test/authorize");
    }

    @Test
    void linkingBindsTheAccountThatStartedItWithoutSwitchingTheSession() throws Exception {
        signedIn(5, Duration.ofMinutes(1));
        http.getSession().setAttribute(WechatWebLoginController.LINK_ATTR, 5L);
        returnsFromWechat("wechat-web-link", "/account");

        controller.callback("CODE", "ST", http, res);

        verify(wechatAuth).link(5L, scanned());
        assertThat(res.getRedirectedUrl()).isEqualTo("/account?wechat=linked");
        verify(login, never()).establish(any(), any(), any());

        // 期间换了账号：不绑
        signedIn(6, Duration.ofMinutes(1));
        http.getSession().setAttribute(WechatWebLoginController.LINK_ATTR, 5L);
        MockHttpServletResponse switched = new MockHttpServletResponse();
        controller.callback("CODE", "ST", http, switched);
        assertThat(switched.getRedirectedUrl()).isEqualTo("/account?wechat=error");
        verify(wechatAuth, never()).link(org.mockito.ArgumentMatchers.eq(6L), any());
    }

    @Test
    void linkingAWechatOfAnotherAccountIsReportedAsAConflict() throws Exception {
        signedIn(5, Duration.ofMinutes(1));
        http.getSession().setAttribute(WechatWebLoginController.LINK_ATTR, 5L);
        returnsFromWechat("wechat-web-link", "/account");
        org.mockito.Mockito.doThrow(new BizException(UserError.AUTH_WECHAT_ALREADY_BOUND))
                .when(wechatAuth)
                .link(anyLong(), any());

        controller.callback("CODE", "ST", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("/account?wechat=conflict");
    }

    @Test
    void authorizationUrlAsksForTheQrLoginScope() {
        WechatWebLoginClient client = new WechatWebLoginClient(null, "wxWEB", "secret", "https://open.weixin.qq.com");
        assertThat(client.usable()).isTrue();
        assertThat(client.authorizationUrl("https://vsshop.test/cb", "ST"))
                .isEqualTo(
                        "https://open.weixin.qq.com/connect/qrconnect?appid=wxWEB&redirect_uri="
                                + "https%3A%2F%2Fvsshop.test%2Fcb&response_type=code&scope=snsapi_login&state=ST#wechat_redirect");
        assertThat(new WechatWebLoginClient(null, "wxWEB", " ", "https://x").usable())
                .isFalse();
    }
}
