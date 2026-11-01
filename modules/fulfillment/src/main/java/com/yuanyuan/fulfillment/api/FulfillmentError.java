package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 履约模块错误码（前缀 FUL_）。设计明确列出的码在前（多数随迭代 3 使用）；运费模板相关为迭代 2 需要的最小集（变更 #20）。 */
public enum FulfillmentError implements ErrorCode {
    /** 商家发货弹窗的地址版本与当前不一致。 */
    FUL_ADDRESS_CHANGED(ErrorCategory.CONFLICT, "The shipping address has changed. Please refresh."),
    FUL_STATE_INVALID(ErrorCategory.CONFLICT, "This shipment is not in a valid state for this operation."),
    FUL_SELLER_SHIP_FORBIDDEN(ErrorCategory.FORBIDDEN, "This shipment must be shipped by the platform warehouse."),
    FUL_ALREADY_HANDED_OVER(ErrorCategory.CONFLICT, "This package has already been handed over to the carrier."),
    FUL_VOUCHER_INSUFFICIENT(ErrorCategory.BUSINESS_RULE, "Not enough remaining uses on this voucher."),
    FUL_FREIGHT_TEMPLATE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Shipping template not found."),
    /** 规则缺少 ALL 兜底区域、首重 / 续重非法或服务级别重复。 */
    FUL_FREIGHT_TEMPLATE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The shipping template is invalid."),
    /** expectedVersion 不一致。 */
    FUL_FREIGHT_TEMPLATE_CONFLICT(
            ErrorCategory.CONFLICT, "The shipping template was modified. Please refresh and try again."),
    /** 卖家没有可用的运费模板（offer 未指定且无默认模板）；计价记 UNDELIVERABLE 警告。 */
    FUL_NO_FREIGHT_TEMPLATE(ErrorCategory.BUSINESS_RULE, "Shipping is not configured for this seller.");

    private final ErrorCategory category;
    private final String message;

    FulfillmentError(ErrorCategory category, String message) {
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
