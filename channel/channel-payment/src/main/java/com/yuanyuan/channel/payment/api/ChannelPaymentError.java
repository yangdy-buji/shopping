package com.yuanyuan.channel.payment.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 支付渠道错误码（前缀 CHANNEL_，渠道模块共用）。设计只给出 CHANNEL_ERROR 失败原因，其余按需最小集（变更 #20）。 */
public enum ChannelPaymentError implements ErrorCode {
    /** 渠道超时、5xx 或熔断；payment 转为 PAY_CHANNEL_UNAVAILABLE 给调用方。 */
    CHANNEL_PAYMENT_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "The payment service is temporarily unavailable. Please try again."),
    /** 未配置或已停用的 provider。 */
    CHANNEL_PAYMENT_PROVIDER_UNKNOWN(ErrorCategory.INVALID_ARGUMENT, "This payment method is not supported."),
    /** 渠道侧状态不允许（如取消已成功的 PaymentIntent）。 */
    CHANNEL_PAYMENT_STATE(ErrorCategory.CONFLICT, "The payment is not in a valid state for this operation."),
    /** 确认令牌无效或已过期。 */
    CHANNEL_PAYMENT_TOKEN_INVALID(
            ErrorCategory.INVALID_ARGUMENT, "Your payment details have expired. Please re-enter them."),
    /** webhook 验签失败或时间戳超出容忍窗口。 */
    CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Invalid webhook signature.");

    private final ErrorCategory category;
    private final String message;

    ChannelPaymentError(ErrorCategory category, String message) {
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
