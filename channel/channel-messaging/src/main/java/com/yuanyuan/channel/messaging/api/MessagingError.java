package com.yuanyuan.channel.messaging.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 消息渠道错误码（前缀 CHANNEL_）。 */
public enum MessagingError implements ErrorCode {
    CHANNEL_EMAIL_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "We couldn't send the email right now. Please try again in a moment."),
    /** 服务器明确拒绝（5xx）或地址无效：终态，重试不会成功。 */
    CHANNEL_EMAIL_REJECTED(ErrorCategory.BUSINESS_RULE, "This email could not be delivered."),
    /** 渠道没有可用供应商（未配置路由或路由指向未注册的供应商，如一期的短信）：配置问题，重试无意义。 */
    CHANNEL_MESSAGING_NO_PROVIDER(ErrorCategory.INTERNAL, "This message channel is not available right now."),
    /** 退信与投诉回调验签失败、时间戳超出容忍窗口、连接不存在或请求体不是回调事件（web-hook 回 400）。 */
    CHANNEL_MESSAGING_WEBHOOK_SIGNATURE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Invalid webhook signature.");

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
