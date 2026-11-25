package com.yuanyuan.common.web;

import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.ShopMessages;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.web.servlet.LocaleResolver;
import tools.jackson.databind.json.JsonMapper;

/** 过滤器里直接拒绝时的响应（过滤器早于 DispatcherServlet，全局异常处理器管不到）：错误体同形、按请求语言、带 traceId、不缓存。 */
public final class FilterErrors {

    private final JsonMapper json;
    private final ShopMessages messages;
    private final LocaleResolver localeResolver;

    /** @param messages、localeResolver 为 null 时用错误码的英文文案 */
    public FilterErrors(JsonMapper json, ShopMessages messages, LocaleResolver localeResolver) {
        this.json = json;
        this.messages = messages;
        this.localeResolver = localeResolver;
    }

    public void tooLarge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        CommonError code = CommonError.COMMON_INVALID_ARGUMENT;
        Locale locale = localeResolver == null ? Locale.US : localeResolver.resolveLocale(request);
        String message = messages == null
                ? code.defaultMessage()
                : messages.text(code.code() + ".bodyTooLarge", List.of(), code.defaultMessage(), locale);
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter()
                .write(json.writeValueAsString(
                        new ErrorBody(code.code(), message, null, GlobalExceptionHandler.traceId())));
    }
}
