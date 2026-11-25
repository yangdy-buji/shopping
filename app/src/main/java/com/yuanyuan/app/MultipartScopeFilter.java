package com.yuanyuan.app;

import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.ErrorBody;
import com.yuanyuan.common.web.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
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

    private final JsonMapper json;
    private final ObjectProvider<ShopMessages> messages;
    private final ObjectProvider<LocaleResolver> localeResolver;

    MultipartScopeFilter(
            JsonMapper json, ObjectProvider<ShopMessages> messages, ObjectProvider<LocaleResolver> localeResolver) {
        this.json = json;
        this.messages = messages;
        this.localeResolver = localeResolver;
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
        CommonError code = CommonError.COMMON_INVALID_ARGUMENT;
        LocaleResolver resolver = localeResolver.getIfAvailable();
        ShopMessages texts = messages.getIfAvailable();
        String message = texts == null
                ? code.defaultMessage()
                : texts.text(
                        code.code(),
                        List.of(),
                        code.defaultMessage(),
                        resolver == null ? Locale.US : resolver.resolveLocale(request));
        response.setStatus(HttpStatus.CONTENT_TOO_LARGE.value());
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(json.writeValueAsString(new ErrorBody(code.code(), message, null, null)));
    }
}
