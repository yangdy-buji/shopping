package com.yuanyuan.web.admin.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

/**
 * 会话不跨模式（I3，规格 §9 “切换后员工重新登录一次”、§10 权限只信 authz）：PASSPORT 模式只认 Passport 会话与应急会话，LOCAL 模式只认本地会话
 * （没有登录方式属性的旧会话按本地）。不符合的会话吊销设备登录记录并作废，本请求按未登录继续（受保护接口由 AccessInterceptor 返回 401）。
 */
class StaffSessionModeGuardTest {

    final AuthApi auth = mock(AuthApi.class);

    StaffSessionModeGuard guard(StaffMode mode) {
        return new StaffSessionModeGuard(new StaffAuthProperties(mode, new StaffAuthProperties.BreakGlass()), auth);
    }

    static MockHttpServletRequest request(String authMode, Boolean breakGlass) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/admin/v1/session");
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(
                Auth.PRINCIPAL_ATTR,
                new SessionPrincipal(
                        SessionPrincipal.ADMIN,
                        7L,
                        1L,
                        "Staff",
                        Set.of("*"),
                        Instant.now(),
                        Instant.now().plusSeconds(3600),
                        70L));
        if (authMode != null) {
            s.setAttribute(AdminAuthController.AUTH_MODE_ATTR, authMode);
        }
        if (breakGlass != null) {
            s.setAttribute(AdminAuthController.BREAK_GLASS_ATTR, breakGlass);
        }
        req.setSession(s);
        return req;
    }

    boolean kept(StaffMode mode, MockHttpServletRequest req) throws Exception {
        assertThat(guard(mode).interceptor().preHandle(req, new MockHttpServletResponse(), new Object()))
                .isTrue();
        return Auth.current(req).isPresent();
    }

    @Test
    void passportModeKeepsPassportAndBreakGlassSessions() throws Exception {
        assertThat(kept(StaffMode.PASSPORT, request("PASSPORT", null))).isTrue();
        assertThat(kept(StaffMode.PASSPORT, request("LOCAL", true))).isTrue();
        verify(auth, never()).revokeSession(anyString(), anyLong(), anyLong());
    }

    @Test
    void passportModeRevokesLocalSessionsFromBeforeTheSwitch() throws Exception {
        MockHttpServletRequest local = request("LOCAL", null);
        assertThat(kept(StaffMode.PASSPORT, local)).isFalse();
        assertThat(local.getSession(false)).isNull();
        verify(auth).revokeSession(SessionPrincipal.ADMIN, 7L, 70L);

        // 没有登录方式属性（本分支之前建的会话）按本地会话处理
        assertThat(kept(StaffMode.PASSPORT, request(null, null))).isFalse();
        assertThat(kept(StaffMode.PASSPORT, request(null, false))).isFalse();
    }

    @Test
    void localModeRevokesPassportSessionsAfterRollback() throws Exception {
        assertThat(kept(StaffMode.LOCAL, request("PASSPORT", null))).isFalse();
        verify(auth).revokeSession(SessionPrincipal.ADMIN, 7L, 70L);
    }

    @Test
    void localModeKeepsLocalSessionsIncludingOnesWithoutTheAttribute() throws Exception {
        assertThat(kept(StaffMode.LOCAL, request("LOCAL", null))).isTrue();
        assertThat(kept(StaffMode.LOCAL, request(null, null))).isTrue();
        // LOCAL 模式下应急标记没有意义，本地会话照常
        assertThat(kept(StaffMode.LOCAL, request("LOCAL", true))).isTrue();
        verify(auth, never()).revokeSession(anyString(), anyLong(), anyLong());
    }

    @Test
    void alreadyRevokedAuthSessionStillEndsTheBrowserSession() throws Exception {
        doThrow(new BizException(CommonError.COMMON_NOT_FOUND))
                .when(auth)
                .revokeSession(anyString(), anyLong(), anyLong());
        assertThat(kept(StaffMode.PASSPORT, request("LOCAL", null))).isFalse();
    }

    @Test
    void anonymousRequestsPassThrough() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/admin/v1/auth/config");
        assertThat(guard(StaffMode.PASSPORT).interceptor().preHandle(req, new MockHttpServletResponse(), new Object()))
                .isTrue();
        verify(auth, never()).revokeSession(anyString(), anyLong(), anyLong());
    }
}
