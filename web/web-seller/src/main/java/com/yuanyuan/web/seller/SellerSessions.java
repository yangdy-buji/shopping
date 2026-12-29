package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.RequestPaths;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.SellerAccountApi;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 商家员工会话（变更 iteration-5 #1065）。每个请求都按数据库复核：停用员工、改角色、暂停或关闭商家立即生效，不等会话过期。
 * 拦截器早于 common 的 AccessInterceptor，权限判断用的是复核后的权限。
 */
@Component
class SellerSessions implements WebMvcConfigurer {

    static final String PREFIX = "/api/seller/";
    static final int ORDER = -100;
    static final Duration IDLE = Duration.ofHours(4);
    static final Duration ABSOLUTE = Duration.ofHours(12);

    private static final String EPOCH = "shop.sellerSessionEpoch";
    private static final String CURRENT = SellerSessions.class.getName() + ".current";

    private final SellerAccountApi accounts;
    private final Clock clock;

    SellerSessions(SellerAccountApi accounts, Clock clock) {
        this.accounts = accounts;
        this.clock = clock;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new Recheck()).addPathPatterns("/api/**").order(ORDER);
    }

    /** 旧会话连同属性一起作废，再建新的（防会话固定）。 */
    void signIn(HttpServletRequest http, StaffSession s) {
        SessionLogin.logout(http);
        SessionLogin.rotate(http, IDLE);
        Instant now = clock.instant();
        SessionLogin.bind(http, principal(s, now, now.plus(ABSOLUTE)));
        http.getSession(false).setAttribute(EPOCH, s.sessionEpoch());
    }

    /** 本请求已复核过的员工与商家；未登录抛 COMMON_UNAUTHENTICATED。 */
    static StaffSession current(HttpServletRequest http) {
        if (http.getAttribute(CURRENT) instanceof StaffSession s) {
            return s;
        }
        throw new BizException(CommonError.COMMON_UNAUTHENTICATED);
    }

    void recheck(HttpServletRequest http) {
        Optional<SessionPrincipal> p = Auth.current(http);
        if (p.isEmpty()) {
            return;
        }
        SessionPrincipal old = p.get();
        Object epoch = http.getSession(false).getAttribute(EPOCH);
        Optional<StaffSession> s = old.isSellerStaff()
                        && epoch instanceof Integer e
                        && old.absoluteExpiresAt().isAfter(clock.instant())
                ? accounts.session(old.accountId(), e)
                : Optional.empty();
        if (s.isEmpty()) {
            SessionLogin.logout(http);
            return;
        }
        SessionPrincipal fresh = principal(s.get(), old.authenticatedAt(), old.absoluteExpiresAt());
        if (!fresh.equals(old)) {
            SessionLogin.bind(http, fresh);
        }
        http.setAttribute(CURRENT, s.get());
    }

    private static SessionPrincipal principal(StaffSession s, Instant authenticatedAt, Instant expiresAt) {
        return new SessionPrincipal(
                SessionPrincipal.SELLER_STAFF,
                s.staffId(),
                s.sellerId(),
                s.name(),
                // 会话要能序列化，且比较不受集合实现影响
                new HashSet<>(s.permissions()),
                authenticatedAt,
                expiresAt,
                0);
    }

    private final class Recheck implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            // 按规范化路径判断区域，与 AccessInterceptor 一致
            if (RequestPaths.of(request).startsWith(PREFIX)) {
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                recheck(request);
            }
            return true;
        }
    }
}
