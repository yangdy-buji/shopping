package com.yuanyuan.payment.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 支付模块错误码（前缀 PAY_）。设计明确列出的码在前，其余为实现需要的最小集（变更 #20）。 */
public enum PaymentError implements ErrorCode {
    /** 同一支付单有处理中的尝试（如 3DS 进行中），不能再发起。 */
    PAY_IN_PROGRESS(ErrorCategory.CONFLICT, "A payment for this order is already in progress."),
    /** payableToken 的 payDeadline 已过，或 confirmPayment 时超过 expire_at + 1 分钟宽限（读时判定）。 */
    PAY_DEADLINE_EXCEEDED(ErrorCategory.BUSINESS_RULE, "The payment window for this order has closed."),
    /** 支付渠道不可用且无法降级（API 与鉴权规范 §3 示例）。 */
    PAY_CHANNEL_UNAVAILABLE(
            ErrorCategory.UNAVAILABLE, "Payments are temporarily unavailable. Please try again shortly."),
    /** 退款超过该笔交易可退余额。 */
    PAY_REFUND_EXCEEDED(ErrorCategory.BUSINESS_RULE, "The refund amount exceeds the refundable balance."),
    /** 拒付处理中，暂停新退款。 */
    PAY_REFUND_ON_HOLD(ErrorCategory.CONFLICT, "Refunds are on hold while a dispute is open."),
    /** 已保存的支付方式被有效订阅占用（二期）。 */
    PAY_METHOD_IN_USE(ErrorCategory.CONFLICT, "This payment method is used by an active subscription."),
    /** payableToken / riskTicket 验签失败、过期或与支付单不一致。 */
    PAY_TOKEN_INVALID(ErrorCategory.INVALID_ARGUMENT, "The payment request is invalid. Please refresh and try again."),
    /** 支付单已关闭。 */
    PAY_ORDER_CLOSED(ErrorCategory.CONFLICT, "This order has been closed and can no longer be paid."),
    /** 支付单已支付。 */
    PAY_ALREADY_PAID(ErrorCategory.CONFLICT, "This order has already been paid."),
    PAY_ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Payment not found."),
    PAY_REFUND_NOT_FOUND(ErrorCategory.NOT_FOUND, "Refund not found."),
    /** 失败次数过多，须先完成人机验证。 */
    PAY_CAPTCHA_REQUIRED(ErrorCategory.RATE_LIMITED, "Please complete the verification and try again."),
    /** 支付方式身份与 riskTicket 不一致，或风控拒绝（BLOCK）；对买家只给通用提示。 */
    PAY_RISK_REJECTED(
            ErrorCategory.BUSINESS_RULE, "We couldn't process this payment. Please try a different payment method."),
    /** 渠道不支持该操作（如部分退款）。 */
    PAY_CAPABILITY_UNSUPPORTED(ErrorCategory.BUSINESS_RULE, "This operation is not supported for this payment method.");

    private final ErrorCategory category;
    private final String message;

    PaymentError(ErrorCategory category, String message) {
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
