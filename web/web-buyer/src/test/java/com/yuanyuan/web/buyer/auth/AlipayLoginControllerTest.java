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
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AlipayAuthApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.UserError;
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

/** 支付宝登录的跳转与回调（cn-#122）：只认发起授权的浏览器；账户页绑定只绑到发起的账号，不切换登录。 */
class AlipayLoginControllerTest {

    static final Instant NOW = Instant.parse("2026-12-25T18:30:00Z");

    final AlipayLoginClient alipay = mock(AlipayLoginClient.class);
    final AlipayAuthApi alipayAuth = mock(AlipayAuthApi.class);
    final AuthApi auth = mock(AuthApi.class);
    final OidcStateStore states = mock(OidcStateStore.class);
    final BuyerAuthController login = mock(BuyerAuthController.class);
    final AlipayLoginController controller = new AlipayLoginController(
            alipay,
            new AlipayLogin(auth, alipay),
            alipayAuth,
            new OidcClient(RestClient.create(), Clock.systemUTC()),
            states,
            login,
            mock(SysConfig.class),
            "https://vsshop.test",
            "v1",
            new OidcBrowserBinding(true),
            mock(PublicRateLimiter.class),
            Clock.fixed(NOW, ZoneOffset.UTC));

    final MockHttpServletRequest http = new MockHttpServletRequest();
    final MockHttpServletResponse res = new MockHttpServletResponse();

    @BeforeEach
    void setUp() {
        when(auth.loginMethods()).thenReturn(List.of("password", "alipay"));
        when(alipay.usable()).thenReturn(true);
        when(alipay.authorizationUrl(anyString(), anyString())).thenReturn("https://alipay.test/authorize");
        when(alipay.exchange("CODE")).thenReturn("OPENID");
    }

    private void returnsFromAlipay(String kind, String next) {
        when(states.take("ST")).thenReturn(new OidcClient.Pending(kind, "ST", "n", "v", next));
        http.setCookies(new Cookie(OidcBrowserBinding.ALIPAY_COOKIE, OidcBrowserBinding.value("ST")));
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
    void authorizeRedirectsToAlipayAndBindsTheBrowser() throws Exception {
        controller.authorize("//evil.test", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("https://alipay.test/authorize");
        assertThat(res.getHeader("Set-Cookie")).startsWith(OidcBrowserBinding.ALIPAY_COOKIE + "=");
        org.mockito.ArgumentCaptor<OidcClient.Pending> saved =
                org.mockito.ArgumentCaptor.forClass(OidcClient.Pending.class);
        verify(states).save(saved.capture());
        assertThat(saved.getValue().next()).isEqualTo("/");
        verify(alipay)
                .authorizationUrl(
                        "https://vsshop.test/api/buyer/v1/auth/alipay/callback",
                        saved.getValue().state());
    }

    @Test
    void unavailableWhenNotConfiguredOrNotOffered() {
        when(alipay.usable()).thenReturn(false);
        assertThatThrownBy(() -> controller.authorize(null, http, res)).isInstanceOf(BizException.class);
        when(alipay.usable()).thenReturn(true);
        when(auth.loginMethods()).thenReturn(List.of("password"));
        assertThatThrownBy(() -> controller.authorize(null, http, res)).isInstanceOf(BizException.class);
        verify(states, never()).save(any());
    }

    @Test
    void linkedUserIsSignedInAndSentBack() throws Exception {
        returnsFromAlipay("alipay", "/cart");
        AuthApi.BuyerLoginResult r = new AuthApi.BuyerLoginResult(7L, "买家", false);
        when(alipayAuth.login("OPENID")).thenReturn(new AlipayAuthApi.AlipayLoginResult("LOGGED_IN", r, null));

        controller.callback("CODE", "ST", http, res);

        verify(login).establish(r, http, res);
        assertThat(res.getRedirectedUrl()).isEqualTo("/cart");
    }

    @Test
    void firstTimeUserGoesToThePhonePageWithTheTokenKeptInTheSession() throws Exception {
        returnsFromAlipay("alipay", "/cart");
        when(alipayAuth.login("OPENID"))
                .thenReturn(new AlipayAuthApi.AlipayLoginResult("PHONE_REQUIRED", null, "BINDTOKEN"));

        controller.callback("CODE", "ST", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("/login?alipay=bind&next=%2Fcart");
        assertThat(http.getSession().getAttribute(AlipayLoginController.BIND_ATTR))
                .isEqualTo("BINDTOKEN");
        verify(login, never()).establish(any(), any(), any());
    }

    /** 登录 CSRF：别人的 auth_code + state 链接在这个浏览器里打开无效。 */
    @Test
    void callbackFromAnotherBrowserIsRejected() throws Exception {
        returnsFromAlipay("alipay", "/");
        http.setCookies(new Cookie(OidcBrowserBinding.ALIPAY_COOKIE, "other"));

        controller.callback("CODE", "ST", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("/login?alipay=error");
        verify(alipay, never()).exchange(any());
    }

    @Test
    void cancelledOrFailedAuthorizationReturnsToTheLoginPage() throws Exception {
        returnsFromAlipay("alipay", "/cart");
        controller.callback(null, "ST", http, res);
        assertThat(res.getRedirectedUrl()).isEqualTo("/login?alipay=cancelled&next=%2Fcart");

        MockHttpServletResponse second = new MockHttpServletResponse();
        when(alipay.exchange("BAD")).thenThrow(new AlipayLoginClient.AlipayLoginException("isv.code-invalid"));
        controller.callback("BAD", "ST", http, second);
        assertThat(second.getRedirectedUrl()).isEqualTo("/login?alipay=error&next=%2Fcart");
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
        assertThat(fresh.getRedirectedUrl()).isEqualTo("https://alipay.test/authorize");
    }

    @Test
    void linkingBindsTheAccountThatStartedItWithoutSwitchingTheSession() throws Exception {
        signedIn(5, Duration.ofMinutes(1));
        http.getSession().setAttribute(AlipayLoginController.LINK_ATTR, 5L);
        returnsFromAlipay("alipay-link", "/account");

        controller.callback("CODE", "ST", http, res);

        verify(alipayAuth).link(5L, "OPENID");
        assertThat(res.getRedirectedUrl()).isEqualTo("/account?alipay=linked");
        verify(login, never()).establish(any(), any(), any());

        // 期间换了账号：不绑
        signedIn(6, Duration.ofMinutes(1));
        http.getSession().setAttribute(AlipayLoginController.LINK_ATTR, 5L);
        MockHttpServletResponse switched = new MockHttpServletResponse();
        controller.callback("CODE", "ST", http, switched);
        assertThat(switched.getRedirectedUrl()).isEqualTo("/account?alipay=error");
        verify(alipayAuth, never()).link(org.mockito.ArgumentMatchers.eq(6L), any());
    }

    @Test
    void linkingAnAlipayOfAnotherAccountIsReportedAsAConflict() throws Exception {
        signedIn(5, Duration.ofMinutes(1));
        http.getSession().setAttribute(AlipayLoginController.LINK_ATTR, 5L);
        returnsFromAlipay("alipay-link", "/account");
        org.mockito.Mockito.doThrow(new BizException(UserError.AUTH_ALIPAY_ALREADY_BOUND))
                .when(alipayAuth)
                .link(anyLong(), any());

        controller.callback("CODE", "ST", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("/account?alipay=conflict");
    }
}
