package com.yuanyuan.report.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 报表模块错误码（前缀 REPORT_；迭代 4 切片 1，变更 iteration-4 #21）。 */
public enum ReportError implements ErrorCode {
    /** 期间非法：起止为空、起晚于止，或超过最长天数。 */
    REPORT_INVALID_PERIOD(ErrorCategory.INVALID_ARGUMENT, "The report period is invalid."),
    /** 账本科目余额借贷不平：导出失败并告警（通知与统计 §7.1）。 */
    REPORT_LEDGER_UNBALANCED(ErrorCategory.INTERNAL, "The ledger is out of balance; export aborted."),
    /** 该组合不支持按现行规则复核（只有不依赖执行时刻的组合可复核，变更 iteration-5 #721）。 */
    REPORT_RECHECK_UNSUPPORTED(ErrorCategory.INVALID_ARGUMENT, "This check cannot be re-evaluated."),
    /** 期初库存估值补记的计算结果与当前账实差额不一致，拒绝补记（变更 iteration-5 #726）。 */
    REPORT_OPENING_VALUATION_MISMATCH(
            ErrorCategory.CONFLICT, "The opening inventory value does not match the current valuation difference.");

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
