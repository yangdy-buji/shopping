package com.yuanyuan.web.open.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.OpenApiKeyApi;
import com.yuanyuan.user.api.OpenApiKeyApi.ApiKeyPrincipal;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

/** 开放接口鉴权的限流顺序（变更 iteration-5 #855）：公开接口按 IP；鉴权失败超限的 IP 不再校验 Key；Key 限流在 scope 判定之前。 */
class ApiKeyInterceptorTest {

    static class Endpoints {
        @OpenAccess(public_ = true)
        void open() {}

        @OpenAccess(scopes = "listing:write")
        void write() {}
    }

    final OpenApiKeyApi keys = mock(OpenApiKeyApi.class);
    final OpenRateLimiter limiter = mock(OpenRateLimiter.class);
    final ApiKeyInterceptor interceptor = new ApiKeyInterceptor(keys, limiter);
    final MockHttpServletResponse response = new MockHttpServletResponse();

    static HandlerMethod handler(String name) throws NoSuchMethodException {
        return new HandlerMethod(new Endpoints(), Endpoints.class.getDeclaredMethod(name));
    }

    static MockHttpServletRequest request(String authorization) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/open/listing/v1/validate");
        r.setRemoteAddr("203.0.113.9");
        if (authorization != null) {
            r.addHeader("Authorization", authorization);
        }
        return r;
    }

    static ApiKeyPrincipal principal(Set<String> scopes) {
        return new ApiKeyPrincipal(1L, 2L, "yy_live_abcd", scopes);
    }

    @Test
    void publicEndpointsAreLimitedPerIpWithoutTouchingKeys() throws Exception {
        assertThat(interceptor.preHandle(request(null), response, handler("open")))
                .isTrue();
        verify(limiter).publicPerIp("203.0.113.9");
        verify(keys, never()).authenticate(anyString());
    }

    @Test
    void anIpOverTheAuthFailureLimitIsRejectedBeforeTheKeyIsLookedUp() {
        doThrow(new BizException(OpenError.OPEN_RATE_LIMITED))
                .when(limiter)
                .rejectIfAuthFailuresExceeded("203.0.113.9");
        assertThatThrownBy(() -> interceptor.preHandle(request("Bearer yy_live_x"), response, handler("write")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("OPEN_RATE_LIMITED");
        verify(keys, never()).authenticate(anyString());
        assertThat(response.getHeader("WWW-Authenticate")).isNull();
    }

    @Test
    void onlyFailedAuthenticationsAreCounted() throws Exception {
        when(keys.authenticate("bad")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> interceptor.preHandle(request("Bearer bad"), response, handler("write")))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("OPEN_UNAUTHENTICATED");
        verify(limiter).authFailed("203.0.113.9");

        OpenRateLimiter fresh = mock(OpenRateLimiter.class);
        ApiKeyPrincipal p = principal(Set.of("listing:write"));
        when(keys.authenticate("good")).thenReturn(Optional.of(p));
        assertThat(new ApiKeyInterceptor(keys, fresh)
                        .preHandle(request("Bearer good"), new MockHttpServletResponse(), handler("write")))
                .isTrue();
        verify(fresh, never()).authFailed(anyString());
        verify(fresh).perKey("yy_live_abcd");
    }

    @Test
    void perKeyLimitAppliesEvenWhenTheScopeIsMissing() {
        ApiKeyPrincipal p = principal(Set.of("listing:read"));
        when(keys.authenticate("readonly")).thenReturn(Optional.of(p));
        assertThatThrownBy(() -> interceptor.preHandle(request("Bearer readonly"), response, handler("write")))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("OPEN_SCOPE_MISSING");
        InOrder order = inOrder(limiter);
        order.verify(limiter).rejectIfAuthFailuresExceeded("203.0.113.9");
        order.verify(limiter).perKey("yy_live_abcd");
    }
}
