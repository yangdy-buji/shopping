package com.yuanyuan.common.web.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

class AccessInterceptorTest {

    static final Instant NOW = Instant.parse("2026-11-09T00:00:00Z");
    final AccessInterceptor interceptor = new AccessInterceptor(Clock.fixed(NOW, ZoneOffset.UTC));

    static class Handlers {
        @PublicEndpoint
        public void login() {}

        @StaffOnly
        public void session() {}

        @RequirePermission("product:offer")
        public void offers() {}

        public void undeclared() {}

        @BuyerOnly
        public void addresses() {}

        public void browse() {}

        @B2bContactOnly
        public void mine() {}
    }

    @Test
    void adminEndpointsDenyByDefault() throws Exception {
        assertThat(call("/api/admin/v1/login", "login", null)).isTrue();
        assertThatThrownBy(() -> call("/api/admin/v1/x", "undeclared", admin(Set.of("*"))))
                .hasMessageContaining("permission");
    }

    @Test
    void permissionChecks() throws Exception {
        assertThat(call("/api/admin/v1/offers", "offers", admin(Set.of("product:offer"))))
                .isTrue();
        assertThat(call("/api/admin/v1/offers", "offers", admin(Set.of("*")))).isTrue();
        assertThatThrownBy(() -> call("/api/admin/v1/offers", "offers", admin(Set.of("cms:home"))))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo("COMMON_FORBIDDEN");
        assertThatThrownBy(() -> call("/api/admin/v1/session", "session", null))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
        assertThatThrownBy(() -> call("/api/admin/v1/session", "session", buyer()))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
    }

    @Test
    void buyerEndpoints() throws Exception {
        assertThat(call("/api/buyer/v1/products", "browse", null)).isTrue();
        assertThat(call("/api/buyer/v1/addresses", "addresses", buyer())).isTrue();
        assertThatThrownBy(() -> call("/api/buyer/v1/addresses", "addresses", null))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
    }

    /** 异步分发（SSE 收尾）是已放行请求的后半段：期间登出不再判一次；首次分发照常判。 */
    @Test
    void asyncDispatchOfAnAdmittedRequestIsNotCheckedAgain() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/v1/session");
        HandlerMethod handler = new HandlerMethod(new Handlers(), "session");
        assertThatThrownBy(() -> interceptor.preHandle(request, new MockHttpServletResponse(), handler))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
        request.setDispatcherType(jakarta.servlet.DispatcherType.ASYNC);
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), handler))
                .isTrue();
    }

    @Test
    void absoluteExpiryInvalidatesSession() {
        SessionPrincipal expired =
                new SessionPrincipal("BUYER", 1, null, "Ann", Set.of(), NOW.minusSeconds(100), NOW.minusSeconds(1), 1);
        assertThatThrownBy(() -> call("/api/buyer/v1/addresses", "addresses", expired))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
    }

    /** 商家后台默认拒绝；平台员工的 "*" 在这里也不通，商家员工进不了运营后台（iteration-5 #1065）。 */
    @Test
    void sellerEndpointsNeedASellerSession() throws Exception {
        SessionPrincipal seller = new SessionPrincipal(
                "SELLER_STAFF", 3, 7L, "Lee", Set.of("product:offer"), NOW, NOW.plusSeconds(60), 0);
        assertThat(call("/api/seller/v1/auth/login", "login", null)).isTrue();
        for (String uri : List.of("/api/seller/v1/x", "/api/seller;x/v1/x", "/api/%73eller/v1/x")) {
            assertThat(call(uri, "offers", seller)).as(uri).isTrue();
            assertThatThrownBy(() -> call(uri, "undeclared", seller)).hasMessageContaining("permission");
            for (SessionPrincipal other : new SessionPrincipal[] {null, buyer(), admin(Set.of("*"))}) {
                assertThatThrownBy(() -> call(uri, "offers", other))
                        .as(uri)
                        .extracting("code")
                        .isEqualTo("COMMON_UNAUTHENTICATED");
            }
        }
        assertThatThrownBy(() -> call("/api/admin/v1/offers", "offers", seller))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
    }

    private boolean call(String uri, String method, SessionPrincipal principal) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
        if (principal != null) {
            req.getSession(true).setAttribute(Auth.PRINCIPAL_ATTR, principal);
        }
        HandlerMethod hm = new HandlerMethod(new Handlers(), Handlers.class.getMethod(method));
        return interceptor.preHandle(req, new MockHttpServletResponse(), hm);
    }

    private static SessionPrincipal admin(Set<String> perms) {
        return new SessionPrincipal("ADMIN", 7, 1L, "Ops", perms, NOW, NOW.plusSeconds(3600), 1);
    }

    private static SessionPrincipal buyer() {
        return new SessionPrincipal("BUYER", 9, null, "Ann", Set.of(), NOW, NOW.plusSeconds(3600), 1);
    }

    /** B2B 与买家、员工会话互不相通：拿别人的会话访问等于没登录。 */
    @Test
    void b2bContactEndpoints() throws Exception {
        assertThat(call("/api/b2b/v1/config", "browse", null)).isTrue();
        for (String uri : List.of(
                "/api/b2b/v1/me", "/api/b2b;x/v1/me", "/api;x=1/b2b/v1/me", "/api/%622b/v1/me", "//api/b2b/v1/me")) {
            assertThat(call(uri, "mine", contact())).as(uri).isTrue();
            for (SessionPrincipal other : new SessionPrincipal[] {null, buyer(), admin(Set.of("*"))}) {
                assertThatThrownBy(() -> call(uri, "mine", other))
                        .as(uri)
                        .extracting("code")
                        .isEqualTo("COMMON_UNAUTHENTICATED");
            }
        }
        assertThatThrownBy(() -> call("/api/buyer/v1/addresses", "addresses", contact()))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
        assertThatThrownBy(() -> call("/api/admin/v1/session", "session", contact()))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
        assertThatThrownBy(() -> call("/api/admin/v1/offers", "offers", contact()))
                .extracting("code")
                .isEqualTo("COMMON_UNAUTHENTICATED");
    }

    @Test
    void authReadsOnlyItsOwnPrincipalType() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/b2b/v1/me");
        assertThat(Auth.b2bContactOptional(req)).isEmpty();
        req.getSession(true).setAttribute(Auth.PRINCIPAL_ATTR, buyer());
        assertThat(Auth.b2bContactOptional(req)).isEmpty();
        assertThatThrownBy(() -> Auth.b2bContact(req)).extracting("code").isEqualTo("COMMON_UNAUTHENTICATED");
        req.getSession(true).setAttribute(Auth.PRINCIPAL_ATTR, contact());
        assertThat(Auth.b2bContact(req).accountId()).isEqualTo(5);
        assertThat(Auth.b2bContact(req).principalName()).isEqualTo("B2B_CONTACT:5");
        assertThatThrownBy(() -> Auth.buyer(req)).extracting("code").isEqualTo("COMMON_UNAUTHENTICATED");
        assertThatThrownBy(() -> Auth.admin(req)).extracting("code").isEqualTo("COMMON_UNAUTHENTICATED");
    }

    private static SessionPrincipal contact() {
        return new SessionPrincipal(
                SessionPrincipal.B2B_CONTACT, 5, null, "Lee", Set.of(), NOW, NOW.plusSeconds(3600), 1);
    }
}
