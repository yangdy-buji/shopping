package com.yuanyuan.common.web;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.ErrorCategory;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全部 web 模块共用的异常处理：BizException → 错误体 + HTTP 状态码（“API 与鉴权规范”§3），其余异常 → 500 只返回 traceId。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ErrorBody> handleBiz(BizException e) {
        if (e.category() == ErrorCategory.INTERNAL || e.category() == ErrorCategory.UNAVAILABLE) {
            log.warn("biz error code={} category={}", e.code(), e.category(), e);
        } else {
            log.info("biz error code={} category={}", e.code(), e.category());
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(e.category().httpStatus());
        if (e.category() == ErrorCategory.RATE_LIMITED && e.details().get("retryAfterSeconds") != null) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(e.details().get("retryAfterSeconds")));
        }
        return builder.body(
                new ErrorBody(e.code(), e.getMessage(), e.details().isEmpty() ? null : e.details(), traceId()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorBody> handleValidation(MethodArgumentNotValidException e) {
        List<Map<String, String>> fields = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> Map.of(
                        "field",
                        fe.getField(),
                        "message",
                        fe.getDefaultMessage() == null ? "invalid" : fe.getDefaultMessage()))
                .toList();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", fields);
        return error(
                CommonError.COMMON_INVALID_ARGUMENT, CommonError.COMMON_INVALID_ARGUMENT.defaultMessage(), details);
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MissingServletRequestParameterException.class,
        MissingRequestHeaderException.class,
        MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ErrorBody> handleBadRequest(Exception e) {
        // 只记异常类型；解析错误的消息可能含请求体片段（个人信息），只在 debug 级别输出
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        log.info(
                "malformed request: {} ({})",
                e.getClass().getSimpleName(),
                root.getClass().getSimpleName());
        log.debug("malformed request detail", e);
        return error(CommonError.COMMON_INVALID_ARGUMENT, "The request is malformed.", null);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorBody> handleNotFound(NoResourceFoundException e) {
        return error(CommonError.COMMON_NOT_FOUND, CommonError.COMMON_NOT_FOUND.defaultMessage(), null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorBody> handleMethod(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(405)
                .body(new ErrorBody("COMMON_METHOD_NOT_ALLOWED", "Method not allowed.", null, traceId()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorBody> handleUnexpected(Exception e) {
        log.error("unexpected error", e);
        return error(CommonError.COMMON_INTERNAL, CommonError.COMMON_INTERNAL.defaultMessage(), null);
    }

    private static ResponseEntity<ErrorBody> error(CommonError code, String message, Map<String, Object> details) {
        return ResponseEntity.status(code.category().httpStatus())
                .body(new ErrorBody(code.code(), message, details, traceId()));
    }

    /**
     * 当前请求的 traceId：优先取 OpenTelemetry 当前 Span（Java Agent 桥接 API）；
     * agent 只把 trace_id 写进日志事件的 MDC 而非线程 MDC，故 MDC 仅作兜底。
     */
    static String traceId() {
        SpanContext ctx = Span.current().getSpanContext();
        if (ctx.isValid()) {
            return ctx.getTraceId();
        }
        String id = MDC.get("trace_id");
        return id != null ? id : MDC.get("traceId");
    }
}
