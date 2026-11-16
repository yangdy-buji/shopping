package com.yuanyuan.web.admin.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.user.api.AuthApi;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 员工会话不跨登录模式（变更 5-#785，规格 §9 “切换后员工重新登录一次”、§10 权限只信 Passport 授权）。会话存在 Redis，换模式重新部署
 * web 与 worker 时不会失效，所以每个带员工会话的 /api/admin 请求在鉴权之前复核会话的登录方式（{@code shop.authMode}）：
 *
 * <ul>
 *   <li>PASSPORT 模式：只认 Passport 会话与应急会话（{@code shop.breakGlass=true}）。切换前的本地会话带着本地角色的权限，且没有
 *       Passport 的事件与对账能管住它（尤其迁移时 skip 的人），一律作废；
 *   <li>LOCAL 模式（含回滚）：只认本地会话；没有该属性的会话（本分支之前建的）按本地。回滚后残留的 Passport 会话权限来自 Passport
 *       授权，而事件与对账已停，一律作废。
 * </ul>
 *
 * 作废 = 吊销设备登录记录并让浏览器会话失效，本请求按未登录继续：受保护接口由 {@code AccessInterceptor} 返回 401，公开接口
 * （{@code /auth/config}、{@code /auth/logout}、Passport 回调）照常可用，登录页能正常打开。须排在 {@code AccessInterceptor}（顺序 0）之前。
 */
@Configuration(proxyBeanMethods = false)
class StaffSessionModeGuard implements WebMvcConfigurer {

    /** 早于 common 的 AccessInterceptor（默认顺序 0）：先作废不符合的会话，再按未登录鉴权。 */
    static final int ORDER = -100;

    private static final Logger log = LoggerFactory.getLogger(StaffSessionModeGuard.class);

    private final StaffAuthProperties staffAuth;
    private final AuthApi auth;

    StaffSessionModeGuard(StaffAuthProperties staffAuth, AuthApi auth) {
        this.staffAuth = staffAuth;
        this.auth = auth;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor()).addPathPatterns("/api/admin/**").order(ORDER);
    }

    HandlerInterceptor interceptor() {
        return new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                check(request);
                return true;
            }
        };
    }

    private void check(HttpServletRequest request) {
        Optional<SessionPrincipal> principal = Auth.current(request).filter(SessionPrincipal::isAdmin);
        HttpSession s = request.getSession(false);
        if (principal.isEmpty() || s == null) {
            return;
        }
        String mode = s.getAttribute(AdminAuthController.AUTH_MODE_ATTR) instanceof String m
                ? m
                : AdminAuthController.MODE_LOCAL;
        if (admits(mode, Boolean.TRUE.equals(s.getAttribute(AdminAuthController.BREAK_GLASS_ATTR)))) {
            return;
        }
        SessionPrincipal p = principal.get();
        log.warn(
                "staff session from another sign-in mode revoked: accountId={} sessionMode={} staffMode={}",
                p.accountId(),
                mode,
                staffAuth.staffMode());
        try {
            auth.revokeSession(p.accountType(), p.accountId(), p.authSessionId());
        } catch (BizException e) {
            // 设备登录记录已不存在或已吊销：浏览器会话照样作废
            log.debug("auth session already gone: error={}", e.code());
        }
        SessionLogin.logout(request);
    }

    private boolean admits(String sessionMode, boolean breakGlass) {
        if (staffAuth.staffMode() == StaffMode.PASSPORT) {
            return AdminAuthController.MODE_PASSPORT.equals(sessionMode)
                    || (AdminAuthController.MODE_LOCAL.equals(sessionMode) && breakGlass);
        }
        return AdminAuthController.MODE_LOCAL.equals(sessionMode);
    }
}
