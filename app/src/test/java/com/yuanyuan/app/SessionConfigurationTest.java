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
        new SessionConfiguration().httpSessionIdResolver(true).setSessionId(get("/api/b2b/v1/me"), response, "sid");
        assertThat(response.getHeader("Set-Cookie"))
                .startsWith("SHOP_B2B_SID=")
                .contains("Path=/")
                .contains("Secure")
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .doesNotContain("Domain");
    }
}
