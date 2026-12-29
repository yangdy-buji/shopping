package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class SessionConfigurationTest {

    static MockHttpServletRequest get(String rawUri) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", rawUri);
        r.setRequestURI(rawUri);
        return r;
    }

    @Test
    void adminPathsWithSemicolonOrEncodingUseTheAdminCookie() {
        // review 修复：曾按原始 getRequestURI() 前缀判断，分号参数 / 百分号编码的管理后台路径会读写买家 Cookie
        assertThat(SessionConfiguration.cookieFor(get("/api/admin/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api;x=1/admin/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api/admin;jsessionid=1/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api/%61dmin/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api//admin/v1/session")))
                .isEqualTo(SessionConfiguration.ADMIN_COOKIE);
    }

    @Test
    void otherPathsUseTheBuyerCookie() {
        assertThat(SessionConfiguration.cookieFor(get("/api/buyer/v1/cart")))
                .isEqualTo(SessionConfiguration.BUYER_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api/administrator")))
                .isEqualTo(SessionConfiguration.BUYER_COOKIE);
    }

    @Test
    void sellerPathsUseTheSellerCookieWhateverTheSpelling() {
        for (String uri : List.of("/api/seller/v1/staff", "/api/seller;x/v1/staff", "/api/%73eller/v1/staff")) {
            assertThat(SessionConfiguration.cookieFor(get(uri))).isEqualTo(SessionConfiguration.SELLER_COOKIE);
        }
    }

    /** B2B 采购商会话用自己的 Cookie；写法变体同样，不会读写买家或员工的 Cookie。 */
    @Test
    void b2bPathsUseTheB2bCookieWhateverTheSpelling() {
        for (String uri : List.of(
                "/api/b2b/v1/me",
                "/api/b2b;x/v1/me",
                "/api;x=1/b2b/v1/me",
                "/api/%622b/v1/me",
                "//api/b2b/v1/me",
                "/api//b2b/v1/me")) {
            assertThat(SessionConfiguration.cookieFor(get(uri))).as(uri).isEqualTo("SHOP_B2B_SID");
        }
        assertThat(SessionConfiguration.cookieFor(get("/api/b2bx/v1/me"))).isEqualTo(SessionConfiguration.BUYER_COOKIE);
        assertThat(SessionConfiguration.cookieFor(get("/api/buyer/v1/b2b/")))
                .isEqualTo(SessionConfiguration.BUYER_COOKIE);
    }

    @Test
    void b2bCookieIsHostOnlyHttpOnlyAndLax() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        new SessionConfiguration()
                .httpSessionIdResolver(true, false)
                .setSessionId(get("/api/b2b/v1/me"), response, "sid");
        assertThat(response.getHeader("Set-Cookie"))
                .startsWith("SHOP_B2B_SID=")
                .contains("Path=/")
                .contains("Secure")
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .doesNotContain("Domain");
    }

    /** 只有 B2B 的 Cookie 持久（90 天），失效时清除；买家、员工仍是会话 Cookie。 */
    @Test
    void onlyTheB2bCookieOutlivesTheBrowser() {
        var resolver = new SessionConfiguration().httpSessionIdResolver(true, false);
        MockHttpServletResponse b2b = new MockHttpServletResponse();
        resolver.setSessionId(get("/api/b2b/v1/me"), b2b, "sid");
        assertThat(b2b.getHeader("Set-Cookie")).contains("Max-Age=7776000");
        MockHttpServletResponse out = new MockHttpServletResponse();
        resolver.expireSession(get("/api/b2b/v1/me"), out);
        assertThat(out.getHeader("Set-Cookie")).startsWith("SHOP_B2B_SID=;").contains("Max-Age=0");
        for (String path : List.of("/api/buyer/v1/cart", "/api/admin/v1/session")) {
            MockHttpServletResponse r = new MockHttpServletResponse();
            resolver.setSessionId(get(path), r, "sid");
            assertThat(r.getHeader("Set-Cookie")).doesNotContain("Max-Age").doesNotContain("Expires");
        }
    }

    /** 请求头会话（中国站 cn-#28）：开关打开、买家接口、原生客户端、没带 SHOP_SID 才读写 X-Session-Token。 */
    @Test
    void nativeBuyerClientsWithoutTheCookieUseTheSessionTokenHeader() {
        var on = new SessionConfiguration().httpSessionIdResolver(true, true);
        MockHttpServletRequest mp = get("/api/buyer/v1/cart");
        mp.addHeader("X-Client-Type", "miniprogram");
        mp.addHeader("X-Session-Token", "abc");
        assertThat(on.resolveSessionIds(mp)).containsExactly("abc");
        MockHttpServletResponse issued = new MockHttpServletResponse();
        on.setSessionId(mp, issued, "new-sid");
        assertThat(issued.getHeader("X-Session-Token")).isEqualTo("new-sid");
        assertThat(issued.getHeader("Set-Cookie")).isNull();

        // 不带 X-Client-Type：按浏览器处理，请求头里的会话 ID 不认
        MockHttpServletRequest browser = get("/api/buyer/v1/cart");
        browser.addHeader("X-Session-Token", "abc");
        assertThat(on.resolveSessionIds(browser)).isEmpty();

        // 带了 Cookie：用 Cookie
        MockHttpServletRequest withCookie = get("/api/buyer/v1/cart");
        withCookie.addHeader("X-Client-Type", "app");
        withCookie.addHeader("X-Session-Token", "abc");
        withCookie.setCookies(new jakarta.servlet.http.Cookie("SHOP_SID", "cookie-sid"));
        assertThat(on.resolveSessionIds(withCookie)).doesNotContain("abc");

        // 非买家接口与开关关闭（美国站）：不认请求头
        MockHttpServletRequest admin = get("/api/admin/v1/session");
        admin.addHeader("X-Client-Type", "app");
        admin.addHeader("X-Session-Token", "abc");
        assertThat(on.resolveSessionIds(admin)).isEmpty();
        assertThat(new SessionConfiguration().httpSessionIdResolver(true, false).resolveSessionIds(mp))
                .isEmpty();
    }
}
