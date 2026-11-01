package com.yuanyuan.web.open.auth;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 开放接口错误码（前缀 OPEN_，归属 web-open）。 */
public enum OpenError implements ErrorCode {
    OPEN_UNAUTHENTICATED(
            ErrorCategory.UNAUTHENTICATED, "A valid API key is required: send Authorization: Bearer <key>."),
    OPEN_SCOPE_MISSING(ErrorCategory.FORBIDDEN, "The API key doesn't have the scope this request needs."),
    OPEN_RATE_LIMITED(ErrorCategory.RATE_LIMITED, "Too many requests. Retry after the time in the Retry-After header."),
    OPEN_ENDPOINT_NOT_DECLARED(ErrorCategory.FORBIDDEN, "This endpoint is not available.");

    private final ErrorCategory category;
    private final String message;

    OpenError(ErrorCategory category, String message) {
        this.category = category;
        this.message = message;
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
        return message;
    }
}
