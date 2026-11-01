package com.yuanyuan.notification.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

public enum NotificationError implements ErrorCode {
    NOTIFY_TEMPLATE_NOT_FOUND(ErrorCategory.INTERNAL, "Something went wrong. Please try again later."),
    NOTIFY_CHANNEL_NOT_SUPPORTED(ErrorCategory.INVALID_ARGUMENT, "This notification channel is not supported.");

    private final ErrorCategory category;
    private final String message;

    NotificationError(ErrorCategory category, String message) {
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
