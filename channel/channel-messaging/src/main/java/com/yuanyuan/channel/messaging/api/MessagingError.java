package com.yuanyuan.channel.messaging.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 消息渠道错误码（前缀 CHANNEL_）。 */
public enum MessagingError implements ErrorCode {
    CHANNEL_EMAIL_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "We couldn't send the email right now. Please try again in a moment.");

    private final ErrorCategory category;
    private final String message;

    MessagingError(ErrorCategory category, String message) {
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
