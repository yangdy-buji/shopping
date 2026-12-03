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

    // ---------------------------------------------------------------- B2B 贸易站

    static final String SITE = "https://site.example.test";

    /** 匿名写也要令牌，没有豁免；写法变体一样。 */
    @Test
    void b2bWritesNeedTheTokenWithoutExemptions() throws Exception {
        CsrfFilter b2b = b2bFilter(List.of(SITE), false);
        for (String uri : List.of(
                "/api/b2b/v1/inquiries",
                "/api/b2b;x/v1/inquiries",
                "/api;x=1/b2b/v1/inquiries",
                "/api/%622b/v1/inquiries",
                "//api/b2b/v1/inquiries",
                "/api/b2b/v1/auth/google/callback",
                "/api/b2b/v1/csp-reports")) {
            MockHttpServletResponse none = run(b2b, "POST", uri, null, null, SITE);
            assertThat(none.getStatus()).as(uri).isEqualTo(403);
            assertThat(none.getContentAsString()).contains("COMMON_FORBIDDEN").contains("session has expired");
            assertThat(none.getHeader("Set-Cookie")).startsWith("XSRF-TOKEN=");
            assertThat(run(b2b, "POST", uri, "abc", "xyz", SITE).getStatus())
                    .as(uri)
                    .isEqualTo(403);
            assertThat(run(b2b, "POST", uri, "abc", "abc", SITE).getStatus())
                    .as(uri)
                    .isEqualTo(200);
        }
    }

    /** GET 不看 Origin，并下发令牌（站点靠 /config 拿到它）。 */
    @Test
    void b2bReadsIssueTheTokenAndIgnoreOrigin() throws Exception {
        MockHttpServletResponse res =
                run(b2bFilter(List.of(SITE), false), "GET", "/api/b2b/v1/config", null, null, "https://evil.test");
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getHeader("Set-Cookie")).startsWith("XSRF-TOKEN=");
    }

    @Test
    void b2bWritesCheckTheOrigin() throws Exception {
        CsrfFilter b2b = b2bFilter(List.of(" https://Site.Example.test/ ", "http://localhost:4321", "", "null"), false);
        for (String ok : List.of(SITE, "HTTPS://SITE.EXAMPLE.TEST", "http://localhost:4321")) {
            assertThat(run(b2b, "POST", "/api/b2b/v1/x", "abc", "abc", ok).getStatus())
                    .as(ok)
                    .isEqualTo(200);
        }
        for (String bad : new String[] {
            null,
            "",
            "null",
            "https://evil.test",
            "http://site.example.test",
            "https://site.example.test:8443",
            "https://site.example.test.evil.test",
            "https://a.site.example.test"
        }) {
            for (String method : List.of("POST", "PUT", "DELETE", "PATCH")) {
                MockHttpServletResponse res = run(b2b, method, "/api/b2b/v1/x", "abc", "abc", bad);
                assertThat(res.getStatus()).as(method + " " + bad).isEqualTo(403);
                assertThat(res.getContentAsString())
                        .contains("COMMON_FORBIDDEN")
                        .contains("permission");
            }
        }
        assertThat(run(b2b, "POST", "/api/b2b;x/v1/x", "abc", "abc", "https://evil.test")
                        .getStatus())
                .isEqualTo(403);
        // 其他区域不看 Origin
        assertThat(run(b2b, "POST", "/api/buyer/v1/x", "abc", "abc", "https://evil.test")
                        .getStatus())
                .isEqualTo(200);
    }

    /** 没配来源：开发环境跳过 Origin（令牌照查），其余环境拒绝全部 B2B 写请求（环境判定见 B2bOriginWiringTest）。 */
    @Test
    void emptyB2bOriginsSkipOnlyOutsideProduction() throws Exception {
        CsrfFilter dev = b2bFilter(List.of(), true);
        assertThat(run(dev, "POST", "/api/b2b/v1/x", "abc", "abc", null).getStatus())
                .isEqualTo(200);
        assertThat(run(dev, "POST", "/api/b2b/v1/x", null, null, null).getStatus())
                .isEqualTo(403);
        CsrfFilter prod = b2bFilter(List.of("  "), false);
        assertThat(run(prod, "POST", "/api/b2b/v1/x", "abc", "abc", SITE).getStatus())
                .isEqualTo(403);
        assertThat(run(prod, "GET", "/api/b2b/v1/config", null, null, null).getStatus())
                .isEqualTo(200);
    }

    private static CsrfFilter b2bFilter(List<String> origins, boolean skipWhenEmpty) {
        return new CsrfFilter(true, null, null, origins, skipWhenEmpty);
    }

    private static MockHttpServletResponse run(
            CsrfFilter f, String method, String uri, String cookie, String header, String origin) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        if (cookie != null) {
            req.setCookies(new Cookie(CsrfFilter.COOKIE, cookie));
        }
        if (header != null) {
            req.addHeader(CsrfFilter.HEADER, header);
        }
        if (origin != null) {
            req.addHeader("Origin", origin);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        f.doFilter(req, res, new MockFilterChain());
        return res;
    }

    // ---------------------------------------------------------------- 请求头会话（中国站 cn-#28）

    private static MockHttpServletResponse nativePost(
            CsrfFilter f, String uri, String clientType, boolean sessionCookie) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", uri);
        if (clientType != null) {
            req.addHeader("X-Client-Type", clientType);
        }
        req.addHeader("X-Session-Token", "sid");
        if (sessionCookie) {
            req.setCookies(new Cookie("SHOP_SID", "c2lk"));
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        f.doFilter(req, res, new MockFilterChain());
        return res;
    }

    @Test
    void headerSessionsOfNativeBuyerClientsSkipTheDoubleSubmitOnlyWhenEnabled() throws Exception {
        CsrfFilter on = new CsrfFilter(true);
        on.setHeaderSessionEnabled(true);
        assertThat(nativePost(on, "/api/buyer/v1/cart/items", "miniprogram", false)
                        .getStatus())
                .isEqualTo(200);
        assertThat(nativePost(on, "/api/buyer/v1/cart/items", "APP", false).getStatus())
                .isEqualTo(200);
        // 不带客户端类型、类型不认识、带了买家 Cookie、非买家接口：照常校验
        assertThat(nativePost(on, "/api/buyer/v1/cart/items", null, false).getStatus())
                .isEqualTo(403);
        assertThat(nativePost(on, "/api/buyer/v1/cart/items", "web", false).getStatus())
                .isEqualTo(403);
        assertThat(nativePost(on, "/api/buyer/v1/cart/items", "miniprogram", true)
                        .getStatus())
                .isEqualTo(403);
        assertThat(nativePost(on, "/api/admin/v1/products", "app", false).getStatus())
                .isEqualTo(403);
        assertThat(nativePost(on, "/api/b2b/v1/inquiries", "app", false).getStatus())
                .isEqualTo(403);
        // 未规范化的路径（.. 段、编码的点、分号参数）不按买家接口放行
        assertThat(nativePost(on, "/api/buyer/../admin/v1/products", "app", false)
                        .getStatus())
                .isEqualTo(403);
        assertThat(nativePost(on, "/api/buyer/%2e%2e/admin/v1/products", "app", false)
                        .getStatus())
                .isEqualTo(403);
        assertThat(nativePost(on, "/api/buyer/..;/admin/v1/products", "app", false)
                        .getStatus())
                .isEqualTo(403);
        assertThat(nativePost(on, "/api/buyer/./v1/cart/items", "app", false).getStatus())
                .isEqualTo(403);
        // 美国站不开：原生客户端也要令牌
        assertThat(nativePost(new CsrfFilter(true), "/api/buyer/v1/cart/items", "miniprogram", false)
                        .getStatus())
                .isEqualTo(403);
    }
}
