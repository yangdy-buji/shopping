package com.yuanyuan.settlement.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 结算模块错误码（前缀 SETTLE_）。设计未列具体码，迭代 2 账本最小版需要的最小集（变更 #20）。 */
public enum SettlementError implements ErrorCode {
    /** 凭证借贷不平（程序缺陷）：拒绝写入或导出失败并告警。 */
    SETTLE_LEDGER_UNBALANCED(ErrorCategory.INTERNAL, "The ledger is out of balance."),
    /** OrderPaid 金额明细之和与 payAmount 不一致：消费失败告警，人工处理。 */
    SETTLE_EVENT_AMOUNT_MISMATCH(ErrorCategory.INTERNAL, "The settlement amounts do not match the order."),
    SETTLE_JOURNAL_NOT_FOUND(ErrorCategory.NOT_FOUND, "Journal entry not found.");

    private final ErrorCategory category;
    private final String message;

    SettlementError(ErrorCategory category, String message) {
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
