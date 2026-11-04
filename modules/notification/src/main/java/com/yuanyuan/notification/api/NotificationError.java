package com.yuanyuan.notification.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

public enum NotificationError implements ErrorCode {
    NOTIFY_TEMPLATE_NOT_FOUND(ErrorCategory.INTERNAL, "Something went wrong. Please try again later."),
    NOTIFY_CHANNEL_NOT_SUPPORTED(ErrorCategory.INVALID_ARGUMENT, "This notification channel is not supported."),
    NOTIFY_PREFERENCE_NOT_AVAILABLE(ErrorCategory.INVALID_ARGUMENT, "This notification option isn't available yet."),
    NOTIFY_UNSUBSCRIBE_LINK_INVALID(ErrorCategory.INVALID_ARGUMENT, "This unsubscribe link isn't valid.");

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
