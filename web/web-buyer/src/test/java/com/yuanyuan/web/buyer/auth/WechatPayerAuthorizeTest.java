package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.WechatAuthApi;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.RestClient;

/** 公众号 JSAPI 付款人静默授权（cn-#68）：snsapi_base、回到付款页；openid 只记在会话里，不登录、不绑账号，也不要求开放微信登录。 */
class WechatPayerAuthorizeTest {

    final WechatClient wechat = mock(WechatClient.class);
    final WechatAuthApi wechatAuth = mock(WechatAuthApi.class);
    final AuthApi auth = mock(AuthApi.class);
    final OidcStateStore states = mock(OidcStateStore.class);
    final BuyerAuthController login = mock(BuyerAuthController.class);
    final WechatConfiguration.WechatProperties props = new WechatConfiguration.WechatProperties(
            null,
            "https://open.weixin.test",
            null,
            new WechatConfiguration.WechatProperties.App("wxH5", "secret"),
            null);
    final com.yuanyuan.web.buyer.site.PublicRateLimiter limiter =
            mock(com.yuanyuan.web.buyer.site.PublicRateLimiter.class);
    final WechatLoginController controller = new WechatLoginController(
            wechat,
            props,
            wechatAuth,
            auth,
            new OidcClient(RestClient.create(), Clock.systemUTC()),
            states,
            login,
            mock(SysConfig.class),
            "https://vsshop.test",
            "v1",
            new OidcBrowserBinding(true),
            limiter);

    /** 全局 review 2026-12-19 S-06：网页授权发起按 IP 限频；支付用的静默授权不限。 */
    @Test
    void wechatAuthorizeIsRateLimitedByIpButThePayerRedirectIsNot() throws Exception {
        org.springframework.mock.web.MockHttpServletRequest http =
                new org.springframework.mock.web.MockHttpServletRequest();
        http.setRemoteAddr("203.0.113.9");
        org.mockito.Mockito.when(auth.loginMethods()).thenReturn(java.util.List.of("wechat"));
        org.mockito.Mockito.doThrow(new com.yuanyuan.common.BizException(
                        com.yuanyuan.common.CommonError.COMMON_RATE_LIMITED,
                        com.yuanyuan.common.CommonError.COMMON_RATE_LIMITED.defaultMessage()))
                .when(limiter)
                .check(com.yuanyuan.web.buyer.site.PublicRateLimiter.AUTH_START, "203.0.113.9", null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.authorize(
                        "/account", http, new org.springframework.mock.web.MockHttpServletResponse()))
                .hasFieldOrPropertyWithValue("code", "COMMON_RATE_LIMITED");
        org.mockito.Mockito.verify(states, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());

        controller.payer("/pay?parent=P1", new org.springframework.mock.web.MockHttpServletResponse());
        org.mockito.Mockito.verify(states).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void authorizeIsSilentAndComesBackToThePaymentPage() throws Exception {
        when(auth.loginMethods()).thenReturn(List.of("phone-otp"));
        MockHttpServletResponse res = new MockHttpServletResponse();

        controller.payer("/pay?parent=P5", res);

        assertThat(res.getRedirectedUrl())
                .startsWith("https://open.weixin.test/connect/oauth2/authorize?appid=wxH5&redirect_uri=")
                .contains("payer-callback")
                .contains("scope=snsapi_base");
        org.mockito.ArgumentCaptor<OidcClient.Pending> saved =
                org.mockito.ArgumentCaptor.forClass(OidcClient.Pending.class);
        verify(states).save(saved.capture());
        assertThat(saved.getValue().provider()).isEqualTo(WechatLoginController.PAYER_PROVIDER);
        assertThat(saved.getValue().next()).isEqualTo("/pay?parent=P5");
        // 浏览器绑定 Cookie：值是 state 的哈希，只发往登录接口
        assertThat(res.getHeader("Set-Cookie"))
                .startsWith(OidcBrowserBinding.WECHAT_COOKIE + "="
                        + OidcBrowserBinding.value(saved.getValue().state()))
                .contains("Path=/api/buyer/v1/auth")
                .contains("HttpOnly")
                .contains("Secure")
                .contains("SameSite=Lax");
    }

    @Test
    void callbackKeepsTheOpenidInTheSessionOnly() throws Exception {
        when(states.take("st"))
                .thenReturn(
                        new OidcClient.Pending(WechatLoginController.PAYER_PROVIDER, "st", "n", "v", "/pay?parent=P5"));
        when(wechat.oauth("wxH5", "secret", "code1")).thenReturn(new WechatClient.Identity("oOA", null));
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.setCookies(
                new jakarta.servlet.http.Cookie(OidcBrowserBinding.WECHAT_COOKIE, OidcBrowserBinding.value("st")));
        MockHttpServletResponse res = new MockHttpServletResponse();

        controller.payerCallback("code1", "st", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("/pay?parent=P5");
        assertThat(http.getSession().getAttribute(WechatPayer.PAYER_ATTR)).isEqualTo("oOA");
        verify(wechatAuth, never()).login(any());
        verify(login, never()).establish(any(), any(), any());
    }

    @Test
    void aLoginStateIsNotAcceptedAsAPayerCallback() throws Exception {
        when(states.take("st")).thenReturn(new OidcClient.Pending("wechat", "st", "n", "v", "/pay"));
        MockHttpServletRequest http = new MockHttpServletRequest();
        MockHttpServletResponse res = new MockHttpServletResponse();

        controller.payerCallback("code1", "st", http, res);

        assertThat(res.getRedirectedUrl()).isEqualTo("/");
        assertThat(http.getSession(false)).isNull();
        verify(wechat, never()).oauth(any(), any(), any());
    }

    /** 全局 review 2026-12-19 S-02：别的浏览器发起的授权（没有绑定 Cookie 或对不上）不能把 openid 记进这个会话。 */
    @Test
    void aCallbackFromAnotherBrowserIsNotRemembered() throws Exception {
        when(states.take("st"))
                .thenReturn(
                        new OidcClient.Pending(WechatLoginController.PAYER_PROVIDER, "st", "n", "v", "/pay?parent=P5"));
        MockHttpServletRequest noCookie = new MockHttpServletRequest();
        MockHttpServletResponse res = new MockHttpServletResponse();
        controller.payerCallback("code1", "st", noCookie, res);
        assertThat(res.getRedirectedUrl()).isEqualTo("/");
        assertThat(noCookie.getSession(false)).isNull();

        MockHttpServletRequest wrong = new MockHttpServletRequest();
        wrong.setCookies(
                new jakarta.servlet.http.Cookie(OidcBrowserBinding.WECHAT_COOKIE, OidcBrowserBinding.value("other")));
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        controller.payerCallback("code1", "st", wrong, res2);
        assertThat(res2.getRedirectedUrl()).isEqualTo("/");
        assertThat(wrong.getSession(false)).isNull();
        verify(wechat, never()).oauth(any(), any(), any());
    }

    @Test
    void loginCallbackRequiresTheBindingCookie() throws Exception {
        when(states.take("st")).thenReturn(new OidcClient.Pending("wechat", "st", "n", "v", "/cart"));
        MockHttpServletRequest http = new MockHttpServletRequest();
        MockHttpServletResponse res = new MockHttpServletResponse();
        controller.callback("code1", "st", http, res);
        assertThat(res.getRedirectedUrl()).isEqualTo("/login?wechat=error");
        verify(wechat, never()).oauth(any(), any(), any());
        verify(login, never()).establish(any(), any(), any());
    }
}
