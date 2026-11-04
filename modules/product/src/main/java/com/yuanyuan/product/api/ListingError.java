package com.yuanyuan.product.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/**
 * 发品协议错误码（前缀 LISTING_）。字段级问题不走错误码，而是作为 {@link ListingProtocolApi.Issue} 返回；
 * 这里只有无法形成提交记录或状态不允许的情况。
 */
public enum ListingError implements ErrorCode {
    LISTING_VALIDATION_FAILED(
            ErrorCategory.BUSINESS_RULE, "The listing document can't be recorded. Fix the reported issues and retry."),
    LISTING_REVISION_CONFLICT(ErrorCategory.CONFLICT, "Revision must be the latest revision + 1 for this externalRef."),
    LISTING_CATEGORY_NOT_FOUND(ErrorCategory.NOT_FOUND, "Category not found."),
    LISTING_SUBMISSION_NOT_FOUND(ErrorCategory.NOT_FOUND, "Submission not found."),
    LISTING_ILLEGAL_STATE(ErrorCategory.CONFLICT, "The submission can't be changed in its current status."),
    LISTING_DOCUMENT_TOO_LARGE(ErrorCategory.INVALID_ARGUMENT, "The listing document is too large (max 256 KB)."),
    LISTING_REJECT_ISSUES_REQUIRED(
            ErrorCategory.INVALID_ARGUMENT, "A rejection needs at least one issue that points to a field or section."),
    LISTING_SKILL_FILE_NOT_FOUND(ErrorCategory.NOT_FOUND, "File not found."),
    LISTING_SKILL_RELEASE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Skill release not found."),
    LISTING_SKILL_RELEASE_STATE(ErrorCategory.CONFLICT, "The skill release can't be changed in its current status."),
    LISTING_SKILL_REVIEW_REQUIRED(
            ErrorCategory.BUSINESS_RULE, "A skill release must be reviewed by someone other than its publisher."),
    LISTING_SKILL_VERSION_PUBLISHED(
            ErrorCategory.CONFLICT, "This version was already published. Published versions can't change."),
    LISTING_SKILL_SHA_MISMATCH(
            ErrorCategory.CONFLICT, "The staged package changed after you opened it. Reload and review it again."),
    LISTING_SKILL_BASE_URL_REQUIRED(
            ErrorCategory.INVALID_ARGUMENT, "Enter the public open-platform URL (http or https)."),
    LISTING_SKILL_PACK_INVALID(ErrorCategory.BUSINESS_RULE, "The skill package can't be staged."),
    LISTING_SKILL_LAST_PUBLISHED(ErrorCategory.CONFLICT, "Publish a newer version before deprecating the last one.");

    private final ErrorCategory category;
    private final String message;

    ListingError(ErrorCategory category, String message) {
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
