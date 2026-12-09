package com.yuanyuan.web.open.auth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.OpenApiKeyApi;
import com.yuanyuan.user.api.OpenApiKeyApi.ApiKeyPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * /open/** 鉴权（API 与鉴权规范 §9）：默认拒绝；{@link OpenAccess#public_()} 放行；其余要求
 * {@code Authorization: Bearer <key>}，经 open-auth 校验后按 Key 限流并按 scope 授权。公开接口按来源 IP 限流；
 * 同一 IP 鉴权失败过多时本分钟内不再校验 Key（变更 iteration-5 #855）。
 * 调用日志只记 Key 前缀、接口与结果，不记明文 Key 与请求体。
 */
public class ApiKeyInterceptor implements HandlerInterceptor {

    public static final String PRINCIPAL_ATTR = "shop.open.principal";
    private static final Logger log = LoggerFactory.getLogger(ApiKeyInterceptor.class);

    private final OpenApiKeyApi keys;
    private final OpenRateLimiter limiter;

    public ApiKeyInterceptor(OpenApiKeyApi keys, OpenRateLimiter limiter) {
        this.keys = keys;
        this.limiter = limiter;
    }

    public static ApiKeyPrincipal principal(HttpServletRequest request) {
        Object p = request.getAttribute(PRINCIPAL_ATTR);
        if (p instanceof ApiKeyPrincipal a) {
            return a;
        }
        throw new BizException(OpenError.OPEN_UNAUTHENTICATED);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        OpenAccess access = AnnotatedElementUtils.findMergedAnnotation(hm.getMethod(), OpenAccess.class);
        if (access == null) {
            access = AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), OpenAccess.class);
        }
        if (access == null) {
            log.warn("open endpoint without access declaration denied: {}", hm.getShortLogMessage());
            throw new BizException(OpenError.OPEN_ENDPOINT_NOT_DECLARED);
        }
        String ip = request.getRemoteAddr();
        if (access.public_()) {
            limiter.publicPerIp(ip);
            return true;
        }
        limiter.rejectIfAuthFailuresExceeded(ip);
        String header = request.getHeader("Authorization");
        String presented = header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)
                ? header.substring(7).trim()
                : null;
        Optional<ApiKeyPrincipal> principal = presented == null ? Optional.empty() : keys.authenticate(presented);
        if (principal.isEmpty()) {
            limiter.authFailed(ip);
            // RFC 6750：401 带质询头（MCP 客户端据此提示配置 API Key）
            response.setHeader("WWW-Authenticate", "Bearer realm=\"open\"");
            throw new BizException(OpenError.OPEN_UNAUTHENTICATED);
        }
        ApiKeyPrincipal p = principal.get();
        request.setAttribute(PRINCIPAL_ATTR, p);
        // 先按 Key 限流再判 scope：缺 scope 的调用同样计入
        limiter.perKey(p.prefix());
        // 声明多个 scope 时满足其一即可
        List<String> required = List.of(access.scopes());
        if (!required.isEmpty() && required.stream().noneMatch(p.scopes()::contains)) {
            throw new BizException(
                    OpenError.OPEN_SCOPE_MISSING,
                    OpenError.OPEN_SCOPE_MISSING.defaultMessage(),
                    Map.of("requiredScopes", required));
        }
        return true;
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (request.getAttribute(PRINCIPAL_ATTR) instanceof ApiKeyPrincipal p) {
            log.info(
                    "open call key={} seller={} {} {} -> {}",
                    p.prefix(),
                    p.sellerId(),
                    request.getMethod(),
                    request.getRequestURI(),
                    response.getStatus());
        }
    }
}
