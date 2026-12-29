package com.yuanyuan.common.web.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.RequestPaths;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.lang.annotation.Annotation;
import java.time.Clock;
import java.util.Arrays;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 接口级访问控制：
 * <ul>
 *   <li>/api/admin：默认拒绝。{@link PublicEndpoint} 放行；{@link StaffOnly} 要求员工会话；
 *       {@link RequirePermission} 要求员工会话且持有任一权限点；三者都没有的接口返回 403。</li>
 *   <li>/api/seller：规则同 /api/admin，会话须为商家员工（{@link SessionPrincipal#isSellerStaff}）。</li>
 *   <li>/api/buyer：{@link BuyerOnly} 要求买家会话，其余允许游客。</li>
 *   <li>/api/b2b：{@link B2bContactOnly} 要求采购商联系人会话，其余允许匿名。</li>
 *   <li>会话到达绝对过期时间即失效（滑动续期也不能越过）。</li>
 * </ul>
 */
public class AccessInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AccessInterceptor.class);

    private final Clock clock;

    public AccessInterceptor(Clock clock) {
        this.clock = clock;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        // 异步分发（SSE 结束时）是同一个已放行的请求收尾：期间登出或会话到期也不再判一次，否则会往已提交的响应里写错误体
        if (request.getDispatcherType() == DispatcherType.ASYNC) {
            return true;
        }
        // 用规范化路径判断区域：原始 URI 可用分号参数或百分号编码绕过前缀比较（见 RequestPaths）
        String path = RequestPaths.of(request);
        Optional<SessionPrincipal> principal = currentValid(request);

        boolean sellerArea = path.startsWith("/api/seller/");
        if (path.startsWith("/api/admin/") || sellerArea) {
            if (has(hm, PublicEndpoint.class)) {
                return true;
            }
            RequirePermission perm = find(hm, RequirePermission.class);
            boolean staffOnly = has(hm, StaffOnly.class);
            if (perm == null && !staffOnly) {
                log.warn("endpoint without permission declaration denied: {}", hm.getShortLogMessage());
                throw new BizException(CommonError.COMMON_FORBIDDEN);
            }
            SessionPrincipal p = principal
                    .filter(sellerArea ? SessionPrincipal::isSellerStaff : SessionPrincipal::isAdmin)
                    .orElseThrow(() -> new BizException(CommonError.COMMON_UNAUTHENTICATED));
            if (perm != null) {
                if (Arrays.stream(perm.value()).noneMatch(p::hasPermission)) {
                    throw new BizException(CommonError.COMMON_FORBIDDEN);
                }
            }
            return true;
        }
        if (path.startsWith("/api/buyer/") && has(hm, BuyerOnly.class)) {
            principal
                    .filter(SessionPrincipal::isBuyer)
                    .orElseThrow(() -> new BizException(CommonError.COMMON_UNAUTHENTICATED));
        }
        if (path.startsWith("/api/b2b/") && has(hm, B2bContactOnly.class)) {
            principal
                    .filter(SessionPrincipal::isB2bContact)
                    .orElseThrow(() -> new BizException(CommonError.COMMON_UNAUTHENTICATED));
        }
        return true;
    }

    private Optional<SessionPrincipal> currentValid(HttpServletRequest request) {
        Optional<SessionPrincipal> p = Auth.current(request);
        if (p.isPresent() && p.get().absoluteExpiresAt().isBefore(clock.instant())) {
            HttpSession s = request.getSession(false);
            if (s != null) {
                s.invalidate();
            }
            return Optional.empty();
        }
        return p;
    }

    private static boolean has(HandlerMethod hm, Class<? extends Annotation> type) {
        return find(hm, type) != null;
    }

    private static <A extends Annotation> A find(HandlerMethod hm, Class<A> type) {
        A a = AnnotatedElementUtils.findMergedAnnotation(hm.getMethod(), type);
        return a != null ? a : AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), type);
    }
}
