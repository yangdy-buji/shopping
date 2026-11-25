package com.yuanyuan.app;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.FilterErrors;
import com.yuanyuan.common.web.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.LocaleResolver;
import tools.jackson.databind.json.JsonMapper;

/**
 * multipart 的大上限（spring.servlet.multipart，12MB）只给 B2B 附件上传用。servlet 的上限是全局的，其他路径保持 Spring Boot 缺省的 1MB：
 * 更大或没声明长度的 multipart 请求直接 413（没有接口收 multipart）。排在来源 IP、边缘密钥之后，会话与 CSRF 之前，不读请求体。
 */
@Component
@Profile("web")
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
class MultipartScopeFilter extends OncePerRequestFilter {

    static final String UPLOADS = "/api/b2b/v1/uploads";
    static final long MAX_ELSEWHERE = 1024 * 1024;

    private final FilterErrors errors;

    @Autowired
    MultipartScopeFilter(
            JsonMapper json, ObjectProvider<ShopMessages> messages, ObjectProvider<LocaleResolver> localeResolver) {
        this(new FilterErrors(json, messages.getIfAvailable(), localeResolver.getIfAvailable()));
    }

    MultipartScopeFilter(FilterErrors errors) {
        this.errors = errors;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String type = request.getContentType();
        return type == null
                || !type.strip().toLowerCase(Locale.ROOT).startsWith("multipart/")
                || UPLOADS.equals(RequestPaths.of(request));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long length = request.getContentLengthLong();
        if (length >= 0 && length <= MAX_ELSEWHERE) {
            chain.doFilter(request, response);
            return;
        }
        errors.tooLarge(request, response);
    }
}
