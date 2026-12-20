package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 第三方登录的浏览器绑定 Cookie（全局 review 2026-12-19 S-02）。 */
class OidcBrowserBindingTest {

    static MockHttpServletRequest with(String value) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        if (value != null) {
            http.setCookies(new Cookie(OidcBrowserBinding.SOCIAL_COOKIE, value));
        }
        return http;
    }

    @Test
    void verifiesOnlyTheBrowserThatStarted() {
        OidcBrowserBinding binding = new OidcBrowserBinding(true);
        String good = OidcBrowserBinding.value("s1");
        assertThat(binding.verify(
                        with(good), new MockHttpServletResponse(), OidcBrowserBinding.SOCIAL_COOKIE, "s1", false))
                .isTrue();
        assertThat(binding.verify(
                        with(good), new MockHttpServletResponse(), OidcBrowserBinding.SOCIAL_COOKIE, "s2", false))
                .isFalse();
        assertThat(binding.verify(
                        with(null), new MockHttpServletResponse(), OidcBrowserBinding.SOCIAL_COOKIE, "s1", false))
                .isFalse();
        assertThat(binding.verify(
                        with(good), new MockHttpServletResponse(), OidcBrowserBinding.SOCIAL_COOKIE, null, false))
                .isFalse();
        // 另一种登录的 Cookie 不通用
        assertThat(binding.verify(
                        with(good), new MockHttpServletResponse(), OidcBrowserBinding.WECHAT_COOKIE, "s1", false))
                .isFalse();
    }

    @Test
    void verifyClearsTheCookie() {
        MockHttpServletResponse res = new MockHttpServletResponse();
        new OidcBrowserBinding(true)
                .verify(with(OidcBrowserBinding.value("s1")), res, OidcBrowserBinding.SOCIAL_COOKIE, "s1", false);
        assertThat(res.getHeader("Set-Cookie"))
                .startsWith(OidcBrowserBinding.SOCIAL_COOKIE + "=;")
                .contains("Max-Age=0");
    }

    @Test
    void crossSitePostCallbackNeedsSameSiteNone() {
        // Apple form_post：跨站 POST 只带 SameSite=None 的 Cookie
        MockHttpServletResponse apple = new MockHttpServletResponse();
        new OidcBrowserBinding(true).issue(apple, OidcBrowserBinding.SOCIAL_COOKIE, "s1", true);
        assertThat(apple.getHeader("Set-Cookie"))
                .contains("SameSite=None")
                .contains("Secure")
                .contains("HttpOnly");

        MockHttpServletResponse google = new MockHttpServletResponse();
        new OidcBrowserBinding(true).issue(google, OidcBrowserBinding.SOCIAL_COOKIE, "s1", false);
        assertThat(google.getHeader("Set-Cookie")).contains("SameSite=Lax").contains("Secure");

        // 未启用安全 Cookie（本机 http）：None 没有 Secure 会被浏览器丢弃，退回 Lax
        MockHttpServletResponse local = new MockHttpServletResponse();
        new OidcBrowserBinding(false).issue(local, OidcBrowserBinding.SOCIAL_COOKIE, "s1", true);
        assertThat(local.getHeader("Set-Cookie")).contains("SameSite=Lax").doesNotContain("Secure");
    }
}
