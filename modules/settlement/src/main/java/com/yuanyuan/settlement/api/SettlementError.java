package com.yuanyuan.settlement.api;

import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;

/** 结算模块错误码（前缀 SETTLE_）。设计未列具体码，迭代 2 账本最小版需要的最小集（变更 #20）。 */
public enum SettlementError implements ErrorCode {
    /** 凭证借贷不平（程序缺陷）：拒绝写入或导出失败并告警。 */
    SETTLE_LEDGER_UNBALANCED(ErrorCategory.INTERNAL, "The ledger is out of balance."),
    /** OrderPaid 金额明细之和与 payAmount 不一致：消费失败告警，人工处理。 */
    SETTLE_EVENT_AMOUNT_MISMATCH(ErrorCategory.INTERNAL, "The settlement amounts do not match the order."),
    SETTLE_JOURNAL_NOT_FOUND(ErrorCategory.NOT_FOUND, "Journal entry not found."),
    // ---- 迭代 3 追加（变更 iteration-3 #32） ----
    /** 事件先于其前置凭证到达（如 OrderShipped 早于 OrderPaid 的凭证）：消费失败，由事件发布登记重试。 */
    SETTLE_EVENT_OUT_OF_ORDER(ErrorCategory.CONFLICT, "The prerequisite ledger entry is not recorded yet."),
    /** 退款冲减超过该子单已入账的合同负债与收入：消费失败告警，人工处理。 */
    SETTLE_REFUND_EXCEEDS_BOOKED(ErrorCategory.INTERNAL, "The refund exceeds the booked revenue for this order."),
    // ---- 平台 SPI S7（platform-spi #901） ----
    /** 直发成本入账开关 settlement.dropship-cost 关闭时调用补记：先打开开关。 */
    SETTLE_DROPSHIP_COST_DISABLED(ErrorCategory.CONFLICT, "Dropship cost posting is turned off."),
    // ---- 多商家（iteration-5 #1063） ----
    /** 第三方商家的订单找不到生效的扣点规则：消费失败并重试，配好规则后自动补上，不按 0 扣点处理。 */
    SETTLE_COMMISSION_RULE_MISSING(ErrorCategory.CONFLICT, "No commission rule applies to this seller.");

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
