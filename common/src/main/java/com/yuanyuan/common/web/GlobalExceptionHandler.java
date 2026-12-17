package com.yuanyuan.common.web;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.i18n.ShopMessages;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.util.DisconnectedClientHelper;

/**
 * 全部 web 模块共用的异常处理：BizException → 错误体 + HTTP 状态码（“API 与鉴权规范”§3），其余异常 → 500 只返回 traceId。
 *
 * <p>错误体一律 application/json，不参与内容协商：只接受 PDF 或事件流的请求出错时同样拿到错误体（B2B 站点只放行 JSON，步 2 T6）。
 *
 * <p>提示文案 I18N（设计变更 iteration-4 #230–#232）：错误体 message 按请求 Locale（Accept-Language，支持列表外回退 en-US）从资源文件解析，
 * 回退链见 {@link ShopMessages#text(BizException, Locale)}；日志只记 code 与 key，不记本地化后的文本。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 不在任何错误码枚举里的 405（资源 key 同名）。 */
    static final String METHOD_NOT_ALLOWED = "COMMON_METHOD_NOT_ALLOWED";

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private final ShopMessages messages;

    public GlobalExceptionHandler(ShopMessages messages) {
        this.messages = messages;
    }

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ErrorBody> handleBiz(BizException e, Locale locale, HttpServletResponse response) {
        if (streamStarted(response)) {
            log.warn("biz error after the stream started code={} key={}", e.code(), e.messageKey());
            return null;
        }
        if (e.category() == ErrorCategory.INTERNAL || e.category() == ErrorCategory.UNAVAILABLE) {
            log.warn("biz error code={} key={} category={}", e.code(), e.messageKey(), e.category(), e);
        } else {
            log.info("biz error code={} key={} category={}", e.code(), e.messageKey(), e.category());
        }
        ResponseEntity.BodyBuilder builder = json(e.category().httpStatus());
        if (e.category() == ErrorCategory.RATE_LIMITED && e.details().get("retryAfterSeconds") != null) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(e.details().get("retryAfterSeconds")));
        }
        return builder.body(new ErrorBody(
                e.code(), messages.text(e, locale), e.details().isEmpty() ? null : e.details(), traceId()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorBody> handleValidation(MethodArgumentNotValidException e, Locale locale) {
        List<Map<String, String>> fields = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> Map.of(
                        "field",
                        fe.getField(),
                        "message",
                        fe.getDefaultMessage() == null ? "invalid" : fe.getDefaultMessage()))
                .toList();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", fields);
        // 字段级 message 来自 Bean Validation 注解（第二阶段随校验消息一起本地化，见 i18n-plan.md）
        return error(CommonError.COMMON_INVALID_ARGUMENT, null, details, locale);
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MissingServletRequestParameterException.class,
        MissingRequestHeaderException.class,
        MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ErrorBody> handleBadRequest(Exception e, Locale locale) {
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
        return error(CommonError.COMMON_INVALID_ARGUMENT, "malformed", null, locale);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorBody> handleNotFound(NoResourceFoundException e, Locale locale) {
        return error(CommonError.COMMON_NOT_FOUND, null, null, locale);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorBody> handleMethod(HttpRequestMethodNotSupportedException e, Locale locale) {
        return json(405)
                .body(new ErrorBody(
                        METHOD_NOT_ALLOWED,
                        messages.text(METHOD_NOT_ALLOWED, List.of(), "Method not allowed.", locale),
                        null,
                        traceId()));
    }

    /** 并发请求撞上数据库死锁或锁等待超时：事务已回滚、什么都没写，调用方重试即可，按 409 返回而不是 500（cn-#75）。 */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<ErrorBody> handleLockConflict(
            PessimisticLockingFailureException e, Locale locale, HttpServletResponse response) {
        log.warn("database lock conflict", e);
        return streamStarted(response) ? null : error(CommonError.COMMON_CONFLICT, "busy", null, locale);
    }

    /** 请求体类型不支持 415，要的响应类型给不了 406：都是调用方的问题，不算服务端错误。 */
    @ExceptionHandler({HttpMediaTypeNotSupportedException.class, HttpMediaTypeNotAcceptableException.class})
    public ResponseEntity<ErrorBody> handleMediaType(HttpMediaTypeException e, Locale locale) {
        log.info("media type rejected: {}", e.getClass().getSimpleName());
        CommonError code = CommonError.COMMON_INVALID_ARGUMENT;
        return ResponseEntity.status(e instanceof HttpMediaTypeNotAcceptableException ? 406 : 415)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ErrorBody(
                        code.code(),
                        messages.text(code.code() + ".malformed", List.of(), code.defaultMessage(), locale),
                        null,
                        traceId()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorBody> handleUnexpected(
            Exception e, Locale locale, HttpServletRequest request, HttpServletResponse response) {
        // 长连接（SSE）的对端断开：容器把写失败作为异步分发的异常送回来，响应早已提交，没有可写的，也不是故障。
        // AsyncRequestNotUsableException 就是“异步响应已不可用”，断开的时机不同时不一定以 ASYNC 分发送回来
        if (e instanceof AsyncRequestNotUsableException
                || (request.getDispatcherType() == DispatcherType.ASYNC
                        && DisconnectedClientHelper.isClientDisconnectedException(e))) {
            log.debug(
                    "client disconnected from an async response: {}",
                    e.getClass().getSimpleName());
            return null;
        }
        log.error("unexpected error", e);
        if (streamStarted(response)) {
            // 响应已是事件流（或已提交）：JSON 错误体写不进去，再写只会二次异常；直接结束，客户端靠重连补齐
            return null;
        }
        return error(CommonError.COMMON_INTERNAL, null, null, locale);
    }

    /** 响应已提交，或已声明为事件流：不能再写 JSON 错误体。 */
    static boolean streamStarted(HttpServletResponse response) {
        String type = response.getContentType();
        return response.isCommitted()
                || (type != null && type.regionMatches(true, 0, MediaType.TEXT_EVENT_STREAM_VALUE, 0, 17));
    }

    /** 错误体一律 JSON，不按 Accept 协商：SSE 客户端带 Accept: text/event-stream，协商不出来会把 404 变成 500。 */
    private static ResponseEntity.BodyBuilder json(int status) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON);
    }

    /** 文案 key = 错误码，variant 非空时 {@code CODE.variant}；缺 key 回退错误码默认文案。 */
    private ResponseEntity<ErrorBody> error(
            CommonError code, String variant, Map<String, Object> details, Locale locale) {
        String key = variant == null ? code.code() : code.code() + "." + variant;
        String message = messages.text(key, List.of(), code.defaultMessage(), locale);
        return json(code.category().httpStatus()).body(new ErrorBody(code.code(), message, details, traceId()));
    }

    /**
     * 当前请求的 traceId：优先取 OpenTelemetry 当前 Span（Java Agent 桥接 API）；
     * agent 只把 trace_id 写进日志事件的 MDC 而非线程 MDC，故 MDC 仅作兜底。
     */
    public static String traceId() {
        SpanContext ctx = Span.current().getSpanContext();
        if (ctx.isValid()) {
            return ctx.getTraceId();
        }
        String id = MDC.get("trace_id");
        return id != null ? id : MDC.get("traceId");
    }
}
