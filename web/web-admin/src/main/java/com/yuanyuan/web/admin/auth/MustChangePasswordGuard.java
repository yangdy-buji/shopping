package com.yuanyuan.web.admin.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.RequestPaths;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 须先改密的员工会话（重置凭证后的首次登录，{@link AdminAuthController#MUST_CHANGE_PASSWORD_ATTR}）在改密之前只能访问登录相关接口
 * （{@code /auth/**}：改密、登出、登录配置）与 {@code /session}，其余后台接口一律 403。原先这个标记只返回给前端做跳转，
 * 拿着临时密码直接调接口不受限制（全局 review 2026-12-19 S-03）。排在 {@link StaffSessionModeGuard} 之后、{@code AccessInterceptor} 之前。
 */
@Configuration(proxyBeanMethods = false)
class MustChangePasswordGuard implements WebMvcConfigurer {

    static final int ORDER = StaffSessionModeGuard.ORDER + 10;

    private static final String BASE = "/api/admin/v1";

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

    static void check(HttpServletRequest request) {
        HttpSession s = request.getSession(false);
        if (s == null
                || !Boolean.TRUE.equals(s.getAttribute(AdminAuthController.MUST_CHANGE_PASSWORD_ATTR))
                || Auth.current(request).filter(SessionPrincipal::isAdmin).isEmpty()) {
            return;
        }
        // 用规范化路径比较：原始 URI 可用分号参数或百分号编码绕过前缀判断（同 AccessInterceptor）
        String path = RequestPaths.of(request);
        if (path.equals(BASE + "/session") || path.startsWith(BASE + "/auth/")) {
            return;
        }
        throw new BizException(CommonError.COMMON_FORBIDDEN);
    }
}
