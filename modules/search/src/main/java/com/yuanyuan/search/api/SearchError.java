package com.yuanyuan.search.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 搜索与 CMS 错误码（前缀 SEARCH_ / CMS_）。message 是面向用户的英文文案。 */
public enum SearchError implements ErrorCode {
    SEARCH_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "Search is temporarily unavailable. Please try again shortly."),
    SEARCH_PAGE_TOO_DEEP(ErrorCategory.INVALID_ARGUMENT, "Please refine your search to see more results."),
    SEARCH_REBUILD_RUNNING(ErrorCategory.CONFLICT, "An index rebuild is already running."),
    SEARCH_SYNONYM_INVALID(
            ErrorCategory.INVALID_ARGUMENT,
            "Enter at least two different comma-separated terms using letters, numbers, spaces, or ' & . -"),
    SEARCH_RULE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The search rule settings are invalid."),
    SEARCH_TERM_INVALID(ErrorCategory.INVALID_ARGUMENT, "The search term is invalid."),
    SEARCH_REPORT_RANGE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The report date range must be 1 to 92 days."),
    SEARCH_OPS_NOT_FOUND(ErrorCategory.NOT_FOUND, "Search setting not found."),
    SEARCH_OPS_CONFLICT(ErrorCategory.CONFLICT, "This setting was changed by someone else. Refresh and try again."),
    SEARCH_OPS_DUPLICATE(ErrorCategory.CONFLICT, "An active setting for this term already exists."),
    CMS_FLOOR_NOT_FOUND(ErrorCategory.NOT_FOUND, "Floor not found."),
    CMS_FLOOR_CONTENT_INVALID(ErrorCategory.INVALID_ARGUMENT, "The floor content is invalid."),
    CMS_FLOOR_STATE_INVALID(ErrorCategory.BUSINESS_RULE, "This action is not allowed for the floor's current status."),
    CMS_PAGE_NOT_FOUND(ErrorCategory.NOT_FOUND, "This page could not be found."),
    CMS_PAGE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The page content is invalid."),
    CMS_PAGE_SLUG_TAKEN(ErrorCategory.CONFLICT, "Another page already uses this URL."),
    CMS_PAGE_VERSION_CONFLICT(ErrorCategory.CONFLICT, "This page was changed by someone else. Refresh and try again."),
    CMS_PAGE_NO_DRAFT(ErrorCategory.BUSINESS_RULE, "There is no draft to publish."),
    CMS_PAGE_POLICY_NOT_ARCHIVABLE(
            ErrorCategory.BUSINESS_RULE, "Policy pages cannot be taken offline. Publish a new version instead.");

    private final ErrorCategory category;
    private final String message;

    SearchError(ErrorCategory category, String message) {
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
