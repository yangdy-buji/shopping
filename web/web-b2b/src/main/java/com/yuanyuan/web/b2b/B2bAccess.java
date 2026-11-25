package com.yuanyuan.web.b2b;

import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.web.RequestPaths;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * /api/b2b/** 的统一前置，须排在 common 的 AccessInterceptor（顺序 0）之前：
 * <ul>
 *   <li>{@link B2bFeature} 的开关关着 → 404（先于 401，不暴露接口）；
 *   <li>带采购商会话的每个请求核对联系人还是 ACTIVE（被匿名化即刻失效）、登录后没有更正过邮箱：不是就作废会话，本请求按未登录继续；
 *   <li>响应不缓存。
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class B2bAccess implements WebMvcConfigurer {

    static final int ORDER = -100;

    private static final Logger log = LoggerFactory.getLogger(B2bAccess.class);

    private final FeatureFlags flags;
    private final ContactApi contacts;

    B2bAccess(FeatureFlags flags, ContactApi contacts) {
        this.flags = flags;
        this.contacts = contacts;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor()).addPathPatterns("/api/**").order(ORDER);
    }

    HandlerInterceptor interceptor() {
        return new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                // 异步分发（SSE 收尾）是已放行请求的后半段：开关、会话变了也不再判，否则会往已提交的响应里写错误体
                if (request.getDispatcherType() == DispatcherType.ASYNC) {
                    return true;
                }
                // 区域按规范化路径判断，同 EdgeKeyFilter
                if (handler instanceof HandlerMethod hm
                        && RequestPaths.of(request).startsWith(EdgeKeyFilter.PREFIX)) {
                    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                    requireFeature(hm);
                    dropStaleSession(request);
                }
                return true;
            }
        };
    }

    private void requireFeature(HandlerMethod hm) {
        B2bFeature f = AnnotatedElementUtils.findMergedAnnotation(hm.getMethod(), B2bFeature.class);
        if (f == null) {
            f = AnnotatedElementUtils.findMergedAnnotation(hm.getBeanType(), B2bFeature.class);
        }
        if (f != null && !flags.isOn(f.value())) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }

    private void dropStaleSession(HttpServletRequest request) {
        Optional<SessionPrincipal> p = Auth.b2bContactOptional(request);
        if (p.isPresent() && !contacts.sessionValid(p.get().accountId(), B2bSessions.epoch(request))) {
            log.info(
                    "b2b session dropped: contact no longer active or email corrected, contactId={}",
                    p.get().accountId());
            SessionLogin.logout(request);
        }
    }
}
