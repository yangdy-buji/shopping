package com.yuanyuan.common.web.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.ShopMessages;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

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

    /** RFC 8058：邮箱服务商发 POST，不带 Cookie 与令牌头；只豁免这一个精确路径。 */
    @Test
    void oneClickUnsubscribeIsExemptOnlyOnItsExactPath() throws Exception {
        assertThat(run("POST", "/api/buyer/v1/notifications/unsubscribe", null, null)
                        .getStatus())
                .isEqualTo(200);
        assertThat(run("POST", "/api/buyer/v1/notifications/unsubscribe/x", null, null)
                        .getStatus())
                .isEqualTo(403);
        assertThat(run("PUT", "/api/buyer/v1/account/notification-preferences/MARKETING_EMAIL", null, null)
                        .getStatus())
                .isEqualTo(403);
    }

    /** 浏览器按 CSP report-uri 自动 POST 违规报告，不带令牌头；只豁免这一个精确路径（UAT 复核：原先全部 403，指标恒为 0）。 */
    @Test
    void cspReportsAreExemptOnlyOnTheirExactPath() throws Exception {
        assertThat(run("POST", "/api/buyer/v1/csp-reports", null, null).getStatus())
                .isEqualTo(200);
        assertThat(run("POST", "/api/buyer/v1/csp-reports/x", null, null).getStatus())
                .isEqualTo(403);
        assertThat(run("POST", "/api/buyer/v1/csp-reports;x=1/../orders", null, null)
                        .getStatus())
                .isEqualTo(403);
    }

    /** 买家站服务端转发落地触点（平台 SPI K1），不带 Cookie 会话；只豁免这一个精确路径。 */
    @Test
    void touchpointsAreExemptOnlyOnTheirExactPath() throws Exception {
        assertThat(run("POST", "/api/buyer/v1/analytics/touchpoints", null, null)
                        .getStatus())
                .isEqualTo(200);
        assertThat(run("POST", "/api/buyer/v1/analytics/touchpoints/x", null, null)
                        .getStatus())
                .isEqualTo(403);
        assertThat(run("POST", "/api/buyer/v1/analytics/other", null, null).getStatus())
                .isEqualTo(403);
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
    void passportCallbackAndEventsAreExemptOnlyOnTheirExactPaths() throws Exception {
        assertThat(run("POST", "/api/admin/v1/auth/passport/events", null, null).getStatus())
                .isEqualTo(200);
        assertThat(run("POST", "/api/admin/v1/auth/passport/callback", null, null)
                        .getStatus())
                .isEqualTo(200);
        // 退出与其他员工写接口仍校验
        assertThat(run("POST", "/api/admin/v1/auth/passport/logout", null, null).getStatus())
                .isEqualTo(403);
        assertThat(run("POST", "/api/admin/v1/auth/passport/events/x", null, null)
                        .getStatus())
                .isEqualTo(403);
        assertThat(run("POST", "/api/admin/v1/auth/login", null, null).getStatus())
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

    /** 拒绝文案按 Accept-Language 本地化，英文与迁移前逐字一致（提示文案 I18N 第二阶段 Y 组，变更 iteration-4 #274）。 */
    @Test
    void rejectionMessageIsLocalized() throws Exception {
        String english =
                "{\"code\":\"COMMON_FORBIDDEN\",\"message\":\"Your session has expired. Please refresh the page and try again.\"}";
        // 未装配资源（旧构造器）：固定英文
        assertThat(run("POST", "/api/buyer/v1/x", null, null).getContentAsString())
                .isEqualTo(english);

        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename(DefaultMessages.BASENAME);
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        source.setAlwaysUseMessageFormat(true);
        AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver();
        resolver.setSupportedLocales(List.of(Locale.US, Locale.FRENCH));
        resolver.setDefaultLocale(Locale.US);
        CsrfFilter localized = new CsrfFilter(true, new ShopMessages(source), resolver);

        MockHttpServletRequest en = new MockHttpServletRequest("POST", "/api/buyer/v1/x");
        MockHttpServletResponse enRes = new MockHttpServletResponse();
        localized.doFilter(en, enRes, new MockFilterChain());
        assertThat(enRes.getStatus()).isEqualTo(403);
        assertThat(enRes.getContentAsString()).isEqualTo(english);

        MockHttpServletRequest fr = new MockHttpServletRequest("POST", "/api/admin/v1/x");
        fr.addHeader("Accept-Language", "fr");
        MockHttpServletResponse frRes = new MockHttpServletResponse();
        localized.doFilter(fr, frRes, new MockFilterChain());
        assertThat(frRes.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo("{\"code\":\"COMMON_FORBIDDEN\",\"message\":"
                        + "\"Votre session a expiré. Actualisez la page et réessayez.\"}");
        assertThat(CsrfFilter.jsonEscape("a\"b\\c\n")).isEqualTo("a\\\"b\\\\c\\n");
        assertThat(CsrfFilter.jsonEscape("\r\t\u0001")).isEqualTo("\\r\\t\\u0001");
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
