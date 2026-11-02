package com.yuanyuan.common.web.auth;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class CsrfFilterTest {

    final CsrfFilter filter = new CsrfFilter(true);

    @Test
    void issuesTokenOnSafeRequest() throws Exception {
        MockHttpServletResponse res = run("GET", "/api/buyer/v1/x", null, null);
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getHeader("Set-Cookie"))
                .startsWith("XSRF-TOKEN=")
                .contains("SameSite=Lax")
                .contains("Secure")
                .doesNotContain("HttpOnly");
    }

    @Test
    void publicCatalogReadsDoNotSetCookies() throws Exception {
        MockHttpServletResponse res = run("GET", "/api/buyer/v1/catalog/home", null, null);
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getHeader("Set-Cookie")).isNull();
        // 写操作仍校验令牌
        assertThat(run("POST", "/api/buyer/v1/catalog/x", null, null).getStatus())
                .isEqualTo(403);
        // 买家站运行时设置同样可被 CDN 缓存
        assertThat(run("GET", "/api/buyer/v1/site/settings", null, null).getHeader("Set-Cookie"))
                .isNull();
    }

    @Test
    void rejectsUnsafeRequestWithoutMatchingHeader() throws Exception {
        assertThat(run("POST", "/api/buyer/v1/x", null, null).getStatus()).isEqualTo(403);
        assertThat(run("POST", "/api/admin/v1/x", "abc", "xyz").getStatus()).isEqualTo(403);
        assertThat(run("DELETE", "/api/buyer/v1/x", "abc", "abc").getStatus()).isEqualTo(200);
    }

    @Test
    void issuesTokenEvenWhenRejecting() throws Exception {
        MockHttpServletResponse res = run("POST", "/api/admin/v1/auth/login", null, null);
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getHeader("Set-Cookie")).startsWith("XSRF-TOKEN=");
    }

    @Test
    void oidcCallbackIsProtectedByStateNotCsrf() throws Exception {
        assertThat(run("POST", "/api/buyer/v1/auth/apple/callback", null, null).getStatus())
                .isEqualTo(200);
        assertThat(run("POST", "/api/buyer/v1/auth/social/bind", null, null).getStatus())
                .isEqualTo(403);
    }

    @Test
    void supportToolSidebarIsSignedNotCsrf() throws Exception {
        assertThat(run("POST", "/api/admin/v1/cs/tool-sidebar/stub", null, null).getStatus())
                .isEqualTo(200);
        // 只豁免这一条路径：其他 /api/admin 写接口与看似相近的路径仍校验
        assertThat(run("POST", "/api/admin/v1/cs/cases/CS1/notes", null, null).getStatus())
                .isEqualTo(403);
        assertThat(run("POST", "/api/admin/v1/cs/tool-sidebar/stub/extra", null, null)
                        .getStatus())
                .isEqualTo(403);
        assertThat(run("POST", "/api/admin/v1/cs/compensations", null, null).getStatus())
                .isEqualTo(403);
    }

    @Test
    void ignoresOpenApiAndWebhooks() throws Exception {
        assertThat(run("POST", "/open/listing/v1/x", null, null).getStatus()).isEqualTo(200);
        assertThat(run("POST", "/webhooks/stripe", null, null).getStatus()).isEqualTo(200);
    }

    private MockHttpServletResponse run(String method, String uri, String cookie, String header) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        if (cookie != null) {
            req.setCookies(new Cookie(CsrfFilter.COOKIE, cookie));
        }
        if (header != null) {
            req.addHeader(CsrfFilter.HEADER, header);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res;
    }
}
