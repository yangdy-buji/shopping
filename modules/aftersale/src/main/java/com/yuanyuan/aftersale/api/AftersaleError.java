package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 售后模块错误码（前缀 AFTERSALE_，已登记）。设计未列具体码，按售后规则给出的最小集（变更 iteration-3 #32）。 */
public enum AftersaleError implements ErrorCode {
    /** 售后单不存在或不属于当前买家 / 卖家。 */
    AFTERSALE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Return or refund request not found."),
    /** 订单或订单行不存在或不属于当前买家。 */
    AFTERSALE_ORDER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Order not found."),
    /** 该行不支持所选类型或原因（类目不可退、政策不允许、服务已完工等）。 */
    AFTERSALE_NOT_ELIGIBLE(ErrorCategory.BUSINESS_RULE, "This item isn't eligible for this request."),
    /** 超出退货窗口或售后期。 */
    AFTERSALE_WINDOW_EXPIRED(ErrorCategory.BUSINESS_RULE, "The return window for this item has closed."),
    /** INR 在签收后 48 小时内或未过承诺送达上限。 */
    AFTERSALE_NOT_RECEIVED_TOO_EARLY(
            ErrorCategory.BUSINESS_RULE, "Please wait a little longer. Packages sometimes arrive late."),
    /** 同一订单行已有进行中的售后单（aftersale_item_lock）。 */
    AFTERSALE_ITEM_LOCKED(ErrorCategory.CONFLICT, "There is already an open request for this item."),
    /** 申请数量超过剩余可申请数量。 */
    AFTERSALE_QUANTITY_EXCEEDED(ErrorCategory.INVALID_ARGUMENT, "The quantity exceeds what can be returned."),
    /** 金额超过按件上限或行可退余额。 */
    AFTERSALE_AMOUNT_EXCEEDED(ErrorCategory.INVALID_ARGUMENT, "The refund amount exceeds the refundable amount."),
    /** 子单运费锁被其他售后单持有。 */
    AFTERSALE_FREIGHT_LOCKED(ErrorCategory.CONFLICT, "Shipping refund is being processed in another request."),
    /** 退运费超过子单运费可退余额。 */
    AFTERSALE_FREIGHT_EXCEEDED(ErrorCategory.INVALID_ARGUMENT, "The shipping refund exceeds the refundable shipping."),
    AFTERSALE_REASON_INVALID(ErrorCategory.INVALID_ARGUMENT, "Please choose a valid reason."),
    /** 所选原因需要照片或视频凭证。 */
    AFTERSALE_EVIDENCE_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "Please add photos for this reason."),
    /** 须退赠品时未选择处理方式。 */
    AFTERSALE_GIFT_CHOICE_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "Please tell us what to do with the free gift."),
    /** 售后单状态不允许该操作（条件更新影响 0 行）。 */
    AFTERSALE_STATE_INVALID(ErrorCategory.CONFLICT, "This request can't be changed right now. Please refresh."),
    /** 支付单拒付中：暂停自动推进并转人工。 */
    AFTERSALE_DISPUTE_HOLD(ErrorCategory.CONFLICT, "This order is under a payment dispute."),
    /** 退货运单号格式无效或已被其他售后单使用。 */
    AFTERSALE_TRACKING_INVALID(ErrorCategory.INVALID_ARGUMENT, "The tracking number is invalid or already used."),
    /** 超过双人复核阈值的强制退款缺少复核。 */
    AFTERSALE_REVIEW_REQUIRED(ErrorCategory.FORBIDDEN, "A second reviewer is required for this refund."),
    /** 双人复核：复核人不能是发起人（迭代 4 #123）。 */
    AFTERSALE_SELF_REVIEW(ErrorCategory.FORBIDDEN, "You can't review a refund you requested."),
    /**
     * 预付退货面单生成失败（变更 iteration-5 #711）：不可重试或重试用尽，已转客服；买家可改为自寄。
     * variant retrying：承运商临时错误，系统稍后自动重试。
     */
    AFTERSALE_RETURN_LABEL_FAILED(
            ErrorCategory.BUSINESS_RULE,
            "We couldn't create a prepaid return label. You can ship the item yourself and add the tracking number.");

    private final ErrorCategory category;
    private final String message;

    AftersaleError(ErrorCategory category, String message) {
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
