package com.yuanyuan.report.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 报表模块错误码（前缀 REPORT_；迭代 4 切片 1，变更 iteration-4 #21）。 */
public enum ReportError implements ErrorCode {
    /** 期间非法：起止为空、起晚于止，或超过最长天数。 */
    REPORT_INVALID_PERIOD(ErrorCategory.INVALID_ARGUMENT, "The report period is invalid."),
    /** 账本科目余额借贷不平：导出失败并告警（通知与统计 §7.1）。 */
    REPORT_LEDGER_UNBALANCED(ErrorCategory.INTERNAL, "The ledger is out of balance; export aborted.");

    private final ErrorCategory category;
    private final String message;

    ReportError(ErrorCategory category, String message) {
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
