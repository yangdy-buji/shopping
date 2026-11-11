package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

/** 买家会话复核（变更 iteration-5 #701）：节流、封禁后作废会话、须登录接口 401、游客接口按游客继续、显示名更新。 */
class BuyerSessionRecheckTest {

    static final Instant NOW = Instant.parse("2026-11-11T00:00:00Z");

    static class MutableClock extends Clock {
        Instant now = NOW;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    static class Handlers {
        @BuyerOnly
        void mine() {}

        void guest() {}
    }

    final AuthApi auth = mock(AuthApi.class);
    final MutableClock clock = new MutableClock();
    final BuyerSessionRecheck recheck = new BuyerSessionRecheck(auth, clock, Duration.ofMinutes(5));

    static MockHttpServletRequest buyer() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, 42L, null, "Ann", Set.of(), NOW, NOW, 1L));
        return http;
    }

    HandlerInterceptor interceptor() {
        InterceptorRegistry registry = new InterceptorRegistry() {};
        recheck.addInterceptors(registry);
        return recheck.new Interceptor();
    }

    static HandlerMethod handler(String name) throws Exception {
        return new HandlerMethod(new Handlers(), Handlers.class.getDeclaredMethod(name));
    }

    @Test
    void validSessionIsCheckedAtMostOncePerIntervalAndPicksUpANewName() throws Exception {
        when(auth.refreshBuyerSession(42L)).thenReturn(Optional.of("Ann B"));
        MockHttpServletRequest http = buyer();
        HandlerInterceptor i = interceptor();
        assertThat(i.preHandle(http, new MockHttpServletResponse(), handler("mine")))
                .isTrue();
        assertThat(Auth.current(http).orElseThrow().displayName()).isEqualTo("Ann B");
        assertThat(i.preHandle(http, new MockHttpServletResponse(), handler("mine")))
                .isTrue();
        verify(auth, times(1)).refreshBuyerSession(42L);
        clock.now = NOW.plus(Duration.ofMinutes(5));
        i.preHandle(http, new MockHttpServletResponse(), handler("mine"));
        verify(auth, times(2)).refreshBuyerSession(42L);
        // 非控制器处理器、游客请求不复核
        assertThat(i.preHandle(http, new MockHttpServletResponse(), new Object()))
                .isTrue();
        assertThat(i.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), handler("guest")))
                .isTrue();
        verify(auth, times(2)).refreshBuyerSession(anyLong());
    }

    @Test
    void bannedBuyerLosesTheSessionBuyerOnlyIs401AndGuestEndpointsContinueAsGuest() throws Exception {
        when(auth.refreshBuyerSession(42L)).thenReturn(Optional.empty());
        MockHttpServletRequest http = buyer();
        assertThatThrownBy(() -> interceptor().preHandle(http, new MockHttpServletResponse(), handler("mine")))
                .isInstanceOf(BizException.class);
        assertThat(http.getSession(false)).isNull();

        MockHttpServletRequest cart = buyer();
        assertThat(interceptor().preHandle(cart, new MockHttpServletResponse(), handler("guest")))
                .isTrue();
        assertThat(Auth.current(cart)).isEmpty();
    }

    @Test
    void sessionEndpointAlwaysRefreshes() {
        when(auth.refreshBuyerSession(42L)).thenReturn(Optional.of("Ann"));
        MockHttpServletRequest http = buyer();
        SessionPrincipal p = Auth.current(http).orElseThrow();
        assertThat(recheck.refresh(http, p)).contains(p);
        assertThat(recheck.refresh(http, p)).contains(p);
        verify(auth, times(2)).refreshBuyerSession(42L);
        verify(auth, never()).revokeAll(org.mockito.ArgumentMatchers.any(), anyLong());
    }
}
