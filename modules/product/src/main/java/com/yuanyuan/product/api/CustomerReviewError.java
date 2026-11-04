package com.yuanyuan.product.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 评价错误码（前缀 REVIEW_；迭代 5 切片 5B）。用户可见文案在 messages.properties（同名 key）。 */
public enum CustomerReviewError implements ErrorCode {
    REVIEW_NOT_ELIGIBLE(
            ErrorCategory.BUSINESS_RULE, "This item can't be reviewed. Reviews open after your order is completed."),
    REVIEW_ELIGIBILITY_EXPIRED(ErrorCategory.BUSINESS_RULE, "The review period for this item has ended."),
    REVIEW_NOT_FOUND(ErrorCategory.NOT_FOUND, "Review not found."),
    REVIEW_FOLLOW_UP_NOT_ALLOWED(
            ErrorCategory.BUSINESS_RULE, "You can add one follow-up after your review has been submitted."),
    REVIEW_STATE_CONFLICT(ErrorCategory.CONFLICT, "This review can't be changed in its current status."),
    REVIEW_INPUT_INVALID(ErrorCategory.INVALID_ARGUMENT, "Please check your review."),
    REVIEW_OWN_REVIEW(ErrorCategory.BUSINESS_RULE, "You can't vote on or report your own review."),
    REVIEW_MEDIA_UNAVAILABLE(ErrorCategory.BUSINESS_RULE, "Photo uploads are not available right now.");

    private final ErrorCategory category;
    private final String message;

    CustomerReviewError(ErrorCategory category, String message) {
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
