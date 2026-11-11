package com.yuanyuan.web.buyer.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 买家会话复核（变更 iteration-5 #701）：设计以刷新令牌在 refresh 时复核账号状态，一期是服务端会话、没有 refresh，
 * 改为带买家会话的 /api/buyer 请求按会话节流复核（默认每 5 分钟一次，shop.auth.buyer-status-recheck；0 = 每次）。
 * 账号已封禁 / 注销（含绕过后台直接改库）时用户模块吊销该买家全部会话，本请求按未登录继续：须登录的接口返回 401，
 * 游客可用的接口（如购物车）按游客处理。后台封禁本身在提交后立即吊销全部会话，这里只是兜底。
 * GET /auth/session 不经节流，每次复核（{@link #refresh}）。
 */
@Configuration(proxyBeanMethods = false)
class BuyerSessionRecheck implements WebMvcConfigurer {

    static final String CHECKED_AT = "shop.buyerStatusCheckedAt";

    private final AuthApi auth;
    private final Clock clock;
    private final Duration interval;

    BuyerSessionRecheck(AuthApi auth, Clock clock, @Value("${shop.auth.buyer-status-recheck:PT5M}") Duration interval) {
        this.auth = auth;
        this.clock = clock;
        this.interval = interval;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new Interceptor()).addPathPatterns("/api/buyer/**");
    }

    /**
     * 复核当前买家会话：账号仍可登录时返回最新的会话主体（显示名变化时重新写入会话）；否则会话已被吊销，作废本请求的会话并返回空。
     */
    Optional<SessionPrincipal> refresh(HttpServletRequest request, SessionPrincipal p) {
        Optional<String> name = auth.refreshBuyerSession(p.accountId());
        HttpSession s = request.getSession(false);
        if (name.isEmpty()) {
            SessionLogin.logout(request);
            return Optional.empty();
        }
        SessionPrincipal current = p;
        if (s != null) {
            if (!name.get().equals(p.displayName())) {
                current = p.withDisplayName(name.get());
                SessionLogin.bind(request, current);
            }
            s.setAttribute(CHECKED_AT, clock.millis());
        }
        return Optional.of(current);
    }

    boolean due(HttpSession s) {
        Object at = s.getAttribute(CHECKED_AT);
        return !(at instanceof Long last) || clock.millis() - last >= interval.toMillis();
    }

    final class Interceptor implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            if (!(handler instanceof HandlerMethod hm)) {
                return true;
            }
            Optional<SessionPrincipal> p = Auth.current(request).filter(SessionPrincipal::isBuyer);
            HttpSession s = request.getSession(false);
            if (p.isEmpty() || s == null || !due(s)) {
                return true;
            }
            if (refresh(request, p.get()).isEmpty() && buyerOnly(hm)) {
                throw new BizException(CommonError.COMMON_UNAUTHENTICATED);
            }
            return true;
        }

        private boolean buyerOnly(HandlerMethod hm) {
            return AnnotatedElementUtils.hasAnnotation(hm.getMethod(), BuyerOnly.class)
                    || AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), BuyerOnly.class);
        }
    }
}
