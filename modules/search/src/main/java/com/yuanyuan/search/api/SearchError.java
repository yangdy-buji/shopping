package com.yuanyuan.search.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 搜索与 CMS 错误码（前缀 SEARCH_ / CMS_）。message 是面向用户的英文文案。 */
public enum SearchError implements ErrorCode {
    SEARCH_UNAVAILABLE(ErrorCategory.UNAVAILABLE, "Search is temporarily unavailable. Please try again shortly."),
    SEARCH_PAGE_TOO_DEEP(ErrorCategory.INVALID_ARGUMENT, "Please refine your search to see more results."),
    SEARCH_REBUILD_RUNNING(ErrorCategory.CONFLICT, "An index rebuild is already running."),
    CMS_FLOOR_NOT_FOUND(ErrorCategory.NOT_FOUND, "Floor not found."),
    CMS_FLOOR_CONTENT_INVALID(ErrorCategory.INVALID_ARGUMENT, "The floor content is invalid."),
    CMS_FLOOR_STATE_INVALID(ErrorCategory.BUSINESS_RULE, "This action is not allowed for the floor's current status.");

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
