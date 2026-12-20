package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.analytics.api.TouchpointApi;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.web.buyer.analytics.FunnelRecorder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 已登录状态下再次登录：吊销被顶掉的设备登录记录，换账号时不把旧会话属性带给新账号（全局 review 2026-12-19 S-04）。 */
class BuyerLoginEstablishTest {

    static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");

    final AuthApi auth = mock(AuthApi.class);
    final BuyerAuthController controller = new BuyerAuthController(
            auth,
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(SysConfig.class),
            mock(BuyerSessionRecheck.class),
            mock(TouchpointApi.class),
            mock(FunnelRecorder.class),
            "2026-11-01",
            true,
            false);

    MockHttpServletRequest loggedIn(long userId, long authSessionId) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true);
        SessionLogin.bind(
                http,
                new SessionPrincipal(
                        SessionPrincipal.BUYER,
                        userId,
                        null,
                        "A",
                        Set.of(),
                        NOW,
                        NOW.plusSeconds(3600),
                        authSessionId));
        return http;
    }

    @Test
    void switchingAccountsRevokesThePreviousLoginAndDropsItsSessionAttributes() {
        MockHttpServletRequest http = loggedIn(1L, 11L);
        http.getSession(false).setAttribute("shop.buyerStatusCheckedAt", NOW);
        String oldId = http.getSession(false).getId();
        when(auth.recordLogin(any())).thenReturn(new AuthApi.LoginRecord(22L, false));

        String newId =
                controller.establish(new AuthApi.BuyerLoginResult(2L, "B", false), http, new MockHttpServletResponse());

        assertThat(newId).isNotEqualTo(oldId);
        assertThat(http.getSession(false).getAttribute("shop.buyerStatusCheckedAt"))
                .isNull();
        SessionPrincipal now = Auth.current(http).orElseThrow();
        assertThat(now.accountId()).isEqualTo(2L);
        assertThat(now.authSessionId()).isEqualTo(22L);
        // 先建新会话，再吊销旧记录（吊销会删掉记录对应的在线会话，必须在轮换之后）
        InOrder order = inOrder(auth);
        order.verify(auth).recordLogin(any());
        order.verify(auth).revokeSession(SessionPrincipal.BUYER, 1L, 11L);
    }

    @Test
    void signingInAgainAsTheSameAccountKeepsAttributesAndRevokesTheOldRecord() {
        MockHttpServletRequest http = loggedIn(1L, 11L);
        http.getSession(false).setAttribute("shop.wechat.payer", "openid-x");
        when(auth.recordLogin(any())).thenReturn(new AuthApi.LoginRecord(12L, false));

        controller.establish(new AuthApi.BuyerLoginResult(1L, "A", false), http, new MockHttpServletResponse());

        assertThat(http.getSession(false).getAttribute("shop.wechat.payer")).isEqualTo("openid-x");
        verify(auth).revokeSession(SessionPrincipal.BUYER, 1L, 11L);
    }

    @Test
    void aFirstLoginRevokesNothingAndAFailedRevokeDoesNotBreakTheLogin() {
        when(auth.recordLogin(any())).thenReturn(new AuthApi.LoginRecord(5L, true));
        controller.establish(
                new AuthApi.BuyerLoginResult(1L, "A", false),
                new MockHttpServletRequest(),
                new MockHttpServletResponse());
        verify(auth, never()).revokeSession(anyString(), anyLong(), anyLong());

        MockHttpServletRequest http = loggedIn(1L, 11L);
        doThrow(new IllegalStateException("gone")).when(auth).revokeSession(SessionPrincipal.BUYER, 1L, 11L);
        controller.establish(new AuthApi.BuyerLoginResult(2L, "B", false), http, new MockHttpServletResponse());
        assertThat(Auth.current(http).orElseThrow().accountId()).isEqualTo(2L);
    }
}
