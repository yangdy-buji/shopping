package com.yuanyuan.common;

/** 通用错误码（参数校验、鉴权、限流等），见“API 与鉴权规范”§3。 */
public enum CommonError implements ErrorCode {
    COMMON_INVALID_ARGUMENT(ErrorCategory.INVALID_ARGUMENT, "Some fields are invalid."),
    COMMON_UNAUTHENTICATED(ErrorCategory.UNAUTHENTICATED, "Please sign in to continue."),
    COMMON_FORBIDDEN(ErrorCategory.FORBIDDEN, "You don't have permission to do this."),
    COMMON_NOT_FOUND(ErrorCategory.NOT_FOUND, "The requested resource was not found."),
    COMMON_CONFLICT(ErrorCategory.CONFLICT, "The resource was modified. Please refresh and try again."),
    COMMON_IDEMPOTENCY_IN_PROGRESS(ErrorCategory.CONFLICT, "Your request is being processed. Please wait."),
    COMMON_IDEMPOTENCY_KEY_REUSED(
            ErrorCategory.BUSINESS_RULE, "This request key was already used with a different request."),
    COMMON_RATE_LIMITED(ErrorCategory.RATE_LIMITED, "Too many requests. Please try again later."),
    COMMON_INTERNAL(ErrorCategory.INTERNAL, "Something went wrong. Please try again later."),
    COMMON_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "Service is temporarily unavailable. Please try again later."),
    /** 买家接口的 Host 不在 shop.site.hosts 里（中国站设计 §5.3，变更 cn-#4）；列表为空不校验。 */
    COMMON_SITE_HOST_UNKNOWN(ErrorCategory.MISDIRECTED, "This site is not served here."),
    /** 小程序 / App 版本低于 shop.client.min-version.<类型>，或缺版本头（中国站设计 §5.9 第 4 条，变更 cn-#28）。 */
    COMMON_CLIENT_UPGRADE_REQUIRED(ErrorCategory.UPGRADE_REQUIRED, "Please update the app to continue.");

    private final ErrorCategory category;
    private final String defaultMessage;

    CommonError(ErrorCategory category, String defaultMessage) {
        this.category = category;
        this.defaultMessage = defaultMessage;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public ErrorCategory category() {
        return category;
    }

    @Override
    public String defaultMessage() {
        return defaultMessage;
    }
}
