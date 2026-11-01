package com.yuanyuan.channel.logistics.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

public enum LogisticsError implements ErrorCode {
    CHANNEL_ADDRESS_VERIFY_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "We couldn't verify this address right now. Please double-check it.");

    private final ErrorCategory category;
    private final String message;

    LogisticsError(ErrorCategory category, String message) {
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
