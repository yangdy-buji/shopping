package com.yuanyuan.promotion.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 营销模块错误码（前缀 PROMO_）。设计明确列出的码；ORDER_ABORTED 按模块前缀写为 PROMO_ORDER_ABORTED（与 INV_ORDER_ABORTED 一致）。 */
public enum PromotionError implements ErrorCode {
    /** lock 时金额与 expectedDiscount 不一致；交易转为 TRADE_PRICE_CHANGED 让买家确认。 */
    PROMO_QUOTE_CHANGED(ErrorCategory.CONFLICT, "Your discounts have changed. Please review your order."),
    /** 锁定失败（券已被用、预算用尽、名额用尽）；交易不创建订单并提示。 */
    PROMO_LOCK_FAILED(ErrorCategory.CONFLICT, "A discount could not be applied. Please review your order."),
    /** 券不在有效期或不是可用状态。 */
    PROMO_COUPON_UNAVAILABLE(ErrorCategory.BUSINESS_RULE, "This coupon is not available."),
    /** 券状态不允许该操作。 */
    PROMO_COUPON_STATE(ErrorCategory.CONFLICT, "This coupon cannot be used for this operation."),
    /** 领券超过每人限领（合并身份）。 */
    PROMO_CLAIM_LIMIT(ErrorCategory.BUSINESS_RULE, "You have reached the limit for this coupon."),
    /** 付款确认时按支付方式身份复核超限（checkIdentityOnPay）。 */
    PROMO_CLAIM_LIMIT_BY_PAYMENT(
            ErrorCategory.BUSINESS_RULE, "This offer has already been used with this payment method."),
    /** 优惠码输错次数过多，须先人机验证。 */
    PROMO_CODE_CHALLENGE_REQUIRED(ErrorCategory.RATE_LIMITED, "Please complete the verification to continue."),
    /** 优惠码不存在、已过期或已兑换完（迭代 2 SPI 桩一律返回此结果）。 */
    PROMO_CODE_INVALID(ErrorCategory.BUSINESS_RULE, "This promo code is invalid or has expired."),
    /** 父单已释放（tombstone 未过期），迟到的 lock 拒绝（防悬挂）。 */
    PROMO_ORDER_ABORTED(ErrorCategory.CONFLICT, "This order has already been cancelled.");

    private final ErrorCategory category;
    private final String message;

    PromotionError(ErrorCategory category, String message) {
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
