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
    PROMO_ORDER_ABORTED(ErrorCategory.CONFLICT, "This order has already been cancelled."),
    // ---- 迭代 3 追加（变更 iteration-3 #32） ----
    PROMO_PROMOTION_NOT_FOUND(ErrorCategory.NOT_FOUND, "Promotion not found."),
    PROMO_TEMPLATE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Coupon not found."),
    PROMO_COUPON_NOT_FOUND(ErrorCategory.NOT_FOUND, "Coupon not found."),
    /** 券模板不可领取（未开始、已结束、非 CLAIM 发放或不满足人群）。 */
    PROMO_NOT_CLAIMABLE(ErrorCategory.BUSINESS_RULE, "This coupon is not available to claim."),
    /** 券已领完（totalQuantity 用尽）。 */
    PROMO_TEMPLATE_EXHAUSTED(ErrorCategory.BUSINESS_RULE, "This coupon has been fully claimed."),
    /** 带资（bearer = PLATFORM）的活动、券模板或通用码未设预算。 */
    PROMO_BUDGET_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "A budget is required for platform-funded offers."),
    /** 规则非法（阶梯不升序、门槛 ≤ 优惠、赠品池为空、M 选 N 越界、有效期非法等）；details 指出字段。 */
    PROMO_RULE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The promotion rules are invalid."),
    /** 赠品池中的 offer 未上架且非 gift_only，或缺少生效的原价。 */
    PROMO_GIFT_INVALID(ErrorCategory.INVALID_ARGUMENT, "A gift item is not available or has no price."),
    /** 活动或模板状态迁移不允许（如已结束再上线）。 */
    PROMO_STATUS_INVALID(ErrorCategory.CONFLICT, "This status change is not allowed."),
    /** expectedVersion 不一致。 */
    PROMO_VERSION_CONFLICT(ErrorCategory.CONFLICT, "This item was modified. Please refresh and try again.");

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
