package com.yuanyuan.web.admin.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

/**
 * 本地登录轮换会话 id 时会带上旧属性（M5）：同一浏览器先前会话的改密标记、Passport ID Token 等 shop.* 认证属性不能带进新会话。
 */
class AdminAuthControllerSessionTest {

    final AuthApi auth = mock(AuthApi.class);
    final AdminAuthController controller = new AdminAuthController(
            auth, Clock.systemUTC(), new StaffAuthProperties(StaffMode.LOCAL, new StaffAuthProperties.BreakGlass()));

    MockHttpServletRequest staleBrowser() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/admin/v1/auth/login");
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("shop.mustChangePassword", Boolean.TRUE);
        s.setAttribute(PassportLoginController.ID_TOKEN_ATTR, "old.id.token");
        s.setAttribute(AdminAuthController.AUTH_MODE_ATTR, AdminAuthController.MODE_PASSPORT);
        s.setAttribute(AdminAuthController.BREAK_GLASS_ATTR, Boolean.TRUE);
        s.setAttribute("XSRF-unrelated", "keep");
        req.setSession(s);
        return req;
    }

    void loggedIn(boolean mustChange) {
        when(auth.adminLogin(any()))
                .thenReturn(new AuthApi.AdminLoginResult(
                        "LOGGED_IN", 7L, "Ops", Set.of("trade:order:read"), mustChange, null, null, null, false));
        when(auth.recordLogin(any())).thenReturn(new AuthApi.LoginRecord(70L, false));
    }

    @Test
    void localLoginDropsStaleAuthAttributes() {
        loggedIn(false);
        MockHttpServletRequest req = staleBrowser();

        var r = controller.login(new AdminAuthController.LoginRequest("ops@x.test", "pw", "123456"), req);

        HttpSession s = req.getSession(false);
        assertThat(s.getAttribute("shop.mustChangePassword")).isNull();
        assertThat(s.getAttribute(PassportLoginController.ID_TOKEN_ATTR)).isNull();
        assertThat(s.getAttribute(AdminAuthController.BREAK_GLASS_ATTR)).isNull();
        assertThat(s.getAttribute(AdminAuthController.AUTH_MODE_ATTR)).isEqualTo(AdminAuthController.MODE_LOCAL);
        assertThat(s.getAttribute("XSRF-unrelated")).isEqualTo("keep");
        assertThat(r.session().mustChangePassword()).isFalse();
    }

    @Test
    void mustChangePasswordSetByThisLoginIsKept() {
        loggedIn(true);
        MockHttpServletRequest req = staleBrowser();

        var r = controller.login(new AdminAuthController.LoginRequest("ops@x.test", "pw", "123456"), req);

        assertThat(req.getSession(false).getAttribute("shop.mustChangePassword"))
                .isEqualTo(Boolean.TRUE);
        assertThat(r.session().mustChangePassword()).isTrue();
    }
}
