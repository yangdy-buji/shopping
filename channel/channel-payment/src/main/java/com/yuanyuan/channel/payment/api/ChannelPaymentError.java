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
    CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID(ErrorCategory.INVALID_ARGUMENT, "Invalid webhook signature."),
    /**
     * 渠道限流（HTTP 429）：请求未被渠道执行，可按同一幂等键退避重发（review 跟进 B 追加，变更 iteration-4 #184）。
     * 与 UNAVAILABLE 同为暂时性错误，调用方给买家的提示相同。
     */
    CHANNEL_PAYMENT_RATE_LIMITED(
            ErrorCategory.UNAVAILABLE, "The payment service is temporarily unavailable. Please try again."),
    /**
     * 渠道鉴权 / 权限失败（API Key 失效、轮换未生效、权限不足）：请求未被执行，属于配置故障，所有渠道调用都会失败，须立即告警处理；
     * 调用方按暂时性错误保留重试（修复密钥后自动恢复）。
     */
    CHANNEL_PAYMENT_AUTH_FAILED(
            ErrorCategory.UNAVAILABLE, "The payment service is temporarily unavailable. Please try again."),
    /**
     * 退款时渠道报该笔已全额退款（Stripe charge_already_refunded）：钱已经退出去（可能是本系统先前的尝试或渠道后台人工退款），
     * 不能当作“退款失败”释放可退额度，须转人工核对（review 跟进 B 追加，原映射为 STATE）。
     */
    CHANNEL_PAYMENT_ALREADY_REFUNDED(ErrorCategory.CONFLICT, "This payment has already been refunded.");

    /**
     * 异常 details 的键：值为 true 表示请求确定没有发给渠道（熔断挡下，变更 iteration-5 #451）。错误码仍是 UNAVAILABLE，调用方的重试判定不变；
     * 需要区分“没发出”与“结果未知”的调用方（提交确认）用 {@link #notSent} 判断。
     */
    public static final String NOT_SENT_DETAIL = "notSent";

    public static boolean notSent(com.yuanyuan.common.BizException e) {
        return e.details() != null && Boolean.TRUE.equals(e.details().get(NOT_SENT_DETAIL));
    }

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
