package com.yuanyuan.common;

import java.util.Map;
import java.util.Objects;

/**
 * 业务异常。领域代码只抛本异常，由接口模块的全局异常处理器统一转为错误体与 HTTP 状态码（“API 与鉴权规范”§3）。
 *
 * <p>message 是可直接展示给用户的英文文案，不得包含个人信息、SQL 或堆栈；details 可携带字段级错误或最新视图。
 */
public class BizException extends RuntimeException {

    private final String code;
    private final ErrorCategory category;
    private final transient Map<String, Object> details;

    /** 总纲 §11 的原始签名；类别默认为业务规则不满足（422）。新代码优先使用 {@link ErrorCode} 版本。 */
    public BizException(String code, String message) {
        this(code, ErrorCategory.BUSINESS_RULE, message, Map.of(), null);
    }

    public BizException(ErrorCode errorCode) {
        this(errorCode, errorCode.defaultMessage());
    }

    public BizException(ErrorCode errorCode, String message) {
        this(errorCode.code(), errorCode.category(), message, Map.of(), null);
    }

    public BizException(ErrorCode errorCode, String message, Map<String, Object> details) {
        this(errorCode.code(), errorCode.category(), message, details, null);
    }

    public BizException(ErrorCode errorCode, String message, Throwable cause) {
        this(errorCode.code(), errorCode.category(), message, Map.of(), cause);
    }

    protected BizException(
            String code, ErrorCategory category, String message, Map<String, Object> details, Throwable cause) {
        super(message, cause);
        this.code = Objects.requireNonNull(code, "code");
        this.category = Objects.requireNonNull(category, "category");
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public String code() {
        return code;
    }

    public ErrorCategory category() {
        return category;
    }

    public Map<String, Object> details() {
        return details;
    }
}
