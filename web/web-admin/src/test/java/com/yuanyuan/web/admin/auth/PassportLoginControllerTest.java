package com.yuanyuan.web.admin.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffDirectoryApi;
import com.yuanyuan.user.api.StaffSessionRevoker;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** LOCAL 模式下 Passport 登录入口不存在（404），且不触碰 Passport 与授权状态存储（Review Focus 4）。 */
class PassportLoginControllerTest {

    final PassportOidc oidc = mock(PassportOidc.class);
    final PassportStateStore states = mock(PassportStateStore.class);
    final StaffDirectoryApi directory = mock(StaffDirectoryApi.class);
    final PassportStartRateLimiter limiter = mock(PassportStartRateLimiter.class);

    final PassportLoginController local = new PassportLoginController(
            oidc,
            states,
            directory,
            mock(AuthApi.class),
            mock(AuditApi.class),
            new StaffAuthProperties(StaffMode.LOCAL, new StaffAuthProperties.BreakGlass()),
            new PassportProperties(null, null, null, null, null, null, false, "shopping"),
            limiter,
            mock(StaffSessionRevoker.class),
            java.time.Clock.systemUTC(),
            false);

    @Test
    void startAndCallbackAre404InLocalMode() {
        assertThatThrownBy(() -> local.start("/orders", new MockHttpServletRequest(), new MockHttpServletResponse()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_NOT_FOUND));
        assertThatThrownBy(() -> local.callback(
                        "code", "state", null, new MockHttpServletRequest(), new MockHttpServletResponse()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_NOT_FOUND));
        verifyNoInteractions(oidc, states, directory, limiter);
    }

    @Test
    void configReportsLocalModeWithoutConsole() {
        PassportLoginController.StaffAuthConfig c = local.config();
        assertThat(c.mode()).isEqualTo("LOCAL");
        assertThat(c.breakGlass()).isFalse();
        assertThat(c.consoleUrl()).isNull();
        assertThat(c.appKey()).isNull();
    }

    /** PASSPORT 模式下给出应用键：后台成员 / 角色外链按它拼 /apps/{appKey}/…（staging 为 shopping-staging，2026-11-28）。 */
    @Test
    void configReportsPassportAppKey() {
        PassportLoginController passport = new PassportLoginController(
                oidc,
                states,
                directory,
                mock(AuthApi.class),
                mock(AuditApi.class),
                new StaffAuthProperties(StaffMode.PASSPORT, new StaffAuthProperties.BreakGlass()),
                new PassportProperties(
                        "https://passport.example.test",
                        "c",
                        "s",
                        null,
                        null,
                        "https://passport.example.test",
                        false,
                        "shopping-staging"),
                limiter,
                mock(StaffSessionRevoker.class),
                java.time.Clock.systemUTC(),
                false);
        PassportLoginController.StaffAuthConfig c = passport.config();
        assertThat(c.mode()).isEqualTo("PASSPORT");
        assertThat(c.appKey()).isEqualTo("shopping-staging");
        assertThat(c.consoleUrl()).isEqualTo("https://passport.example.test");
    }
}
