package com.yuanyuan.product.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 价格子域错误码（前缀 PRICE_）。message 是面向用户的英文文案。 */
public enum PriceError implements ErrorCode {
    PRICE_OFFER_NOT_FOUND(ErrorCategory.NOT_FOUND, "Offer not found."),
    PRICE_OFFER_NOT_PRICEABLE(
            ErrorCategory.BUSINESS_RULE,
            "This offer can't be priced: its product is not approved yet, or the offer is banned."),
    PRICE_INVALID_AMOUNT(ErrorCategory.INVALID_ARGUMENT, "Price must be greater than 0 with at most 2 decimals."),
    PRICE_INVALID_WINDOW(ErrorCategory.INVALID_ARGUMENT, "The price start and end time are invalid."),
    PRICE_SALE_OVERLAP(ErrorCategory.BUSINESS_RULE, "This sale overlaps another sale of the same offer."),
    PRICE_REGULAR_REQUIRED(ErrorCategory.BUSINESS_RULE, "Set a regular price before scheduling a sale."),
    PRICE_TYPE_NOT_ALLOWED(ErrorCategory.INVALID_ARGUMENT, "This price type can't be changed here."),
    PRICE_GUARDRAIL_BLOCKED(ErrorCategory.BUSINESS_RULE, "The price is outside the allowed range."),
    PRICE_GUARDRAIL_CONFIRM_REQUIRED(
            ErrorCategory.BUSINESS_RULE, "The price change needs confirmation or approval before it takes effect."),
    PRICE_TOO_MANY_ITEMS(ErrorCategory.INVALID_ARGUMENT, "Too many items in one request (max 200)."),
    PRICE_REQUEST_NOT_FOUND(ErrorCategory.NOT_FOUND, "Price change request not found."),
    PRICE_REQUEST_STATE(ErrorCategory.CONFLICT, "This price change request has already been handled."),
    PRICE_SELF_APPROVAL(ErrorCategory.FORBIDDEN, "You can't approve your own price change."),
    PRICE_REASON_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "Please enter a reason."),
    PRICE_EVIDENCE_REQUIRED(ErrorCategory.INVALID_ARGUMENT, "MSRP evidence is required."),
    PRICE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Price not found."),
    PRICE_STATE(ErrorCategory.CONFLICT, "This price can no longer be changed."),
    PRICE_CONCURRENT_UPDATE(
            ErrorCategory.CONFLICT, "The price was changed by someone else. Please refresh and try again.");

    private final ErrorCategory category;
    private final String message;

    PriceError(ErrorCategory category, String message) {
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
