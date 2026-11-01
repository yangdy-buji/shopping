package com.yuanyuan.common.web.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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

    @Test
    void absoluteExpiryInvalidatesSession() {
        SessionPrincipal expired =
                new SessionPrincipal("BUYER", 1, null, "Ann", Set.of(), NOW.minusSeconds(100), NOW.minusSeconds(1), 1);
        assertThatThrownBy(() -> call("/api/buyer/v1/addresses", "addresses", expired))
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
}
