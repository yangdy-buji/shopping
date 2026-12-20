package com.yuanyuan.web.admin.auth;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 须先改密的会话只能访问登录相关接口与 /session（全局 review 2026-12-19 S-03）。 */
class MustChangePasswordGuardTest {

    static MockHttpServletRequest request(String path, Boolean mustChange) {
        MockHttpServletRequest req = StaffSessionModeGuardTest.request(AdminAuthController.MODE_LOCAL, null);
        req.setRequestURI(path);
        if (mustChange != null) {
            req.getSession().setAttribute(AdminAuthController.MUST_CHANGE_PASSWORD_ATTR, mustChange);
        }
        return req;
    }

    @Test
    void blocksBusinessEndpointsUntilPasswordChanged() {
        assertThatThrownBy(() -> MustChangePasswordGuard.check(request("/api/admin/v1/orders", true)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(CommonError.COMMON_FORBIDDEN.code());
        // 分号参数与大小写变体不能绕过
        assertThatThrownBy(() -> MustChangePasswordGuard.check(request("/api/admin/v1/orders;x=/auth/", true)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> MustChangePasswordGuard.check(request("/api/admin/v1/sessions", true)))
                .isInstanceOf(BizException.class);
    }

    @Test
    void allowsSignInEndpointsAndSession() {
        for (String path : new String[] {
            "/api/admin/v1/session",
            "/api/admin/v1/auth/password",
            "/api/admin/v1/auth/logout",
            "/api/admin/v1/auth/config"
        }) {
            assertThatCode(() -> MustChangePasswordGuard.check(request(path, true)))
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void sessionsWithoutTheFlagAreUntouched() {
        assertThatCode(() -> MustChangePasswordGuard.check(request("/api/admin/v1/orders", null)))
                .doesNotThrowAnyException();
        assertThatCode(() -> MustChangePasswordGuard.check(request("/api/admin/v1/orders", false)))
                .doesNotThrowAnyException();
        // 未登录：交给 AccessInterceptor 返回 401
        assertThatCode(() -> MustChangePasswordGuard.check(new MockHttpServletRequest("GET", "/api/admin/v1/orders")))
                .doesNotThrowAnyException();
    }
}
