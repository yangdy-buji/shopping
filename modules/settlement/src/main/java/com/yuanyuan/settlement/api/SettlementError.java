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
    SETTLE_COMMISSION_RULE_MISSING(ErrorCategory.CONFLICT, "No commission rule applies to this seller."),
    // ---- 商家出账（iteration-5 #1064） ----
    /** 扣点规则参数不合法：费率不在 0–100%、缺作用对象、生效时间早于现在。 */
    SETTLE_COMMISSION_RULE_INVALID(ErrorCategory.INVALID_ARGUMENT, "The commission rule is invalid."),
    SETTLE_COMMISSION_RULE_NOT_FOUND(ErrorCategory.NOT_FOUND, "Commission rule not found."),
    /** 平台默认规则只能用新版本替换，停用会让没有单独规则的商家无法入账。 */
    SETTLE_COMMISSION_RULE_DEFAULT(ErrorCategory.CONFLICT, "The platform default rule can only be replaced."),
    SETTLE_BILL_NOT_FOUND(ErrorCategory.NOT_FOUND, "Settlement bill not found."),
    /** 只有待付款的结算单可以登记付款或作废。 */
    SETTLE_BILL_STATE(ErrorCategory.CONFLICT, "This settlement bill can no longer be changed."),
    /** 没有可出账的清分，或净额不为正（留到下期抵扣）。 */
    SETTLE_BILL_EMPTY(ErrorCategory.CONFLICT, "There is nothing to pay out for this seller."),
    /** 货款冻结在商家的渠道账户里，只能转账，不能登记线下付款（#1074）。 */
    SETTLE_BILL_TRANSFER_ONLY(
            ErrorCategory.CONFLICT, "This seller is paid by transfer. Don't record an offline payment."),
    /** 出账后又有订单发起售后或拒付：先作废重新出账，免得把钱付出去。 */
    SETTLE_BILL_ON_HOLD(ErrorCategory.CONFLICT, "Some orders in this bill are now on hold."),
    SETTLE_ADJUSTMENT_NOT_FOUND(ErrorCategory.NOT_FOUND, "Adjustment not found."),
    SETTLE_ADJUSTMENT_STATE(ErrorCategory.CONFLICT, "This adjustment has already been reviewed."),
    SETTLE_REVIEW_REQUIRED(ErrorCategory.FORBIDDEN, "A different reviewer must approve this action."),
    SETTLE_DISPUTE_NOT_LOST(ErrorCategory.CONFLICT, "This dispute has not been lost or accepted yet."),
    SETTLE_HOLD_NOT_FOUND(ErrorCategory.NOT_FOUND, "This hold does not exist or has been released."),
    /** 自营商家不参与商家结算。 */
    SETTLE_SELLER_INVALID(ErrorCategory.INVALID_ARGUMENT, "This seller has no settlement."),
    /** 商家还没有可收款的渠道账户（#1068）。 */
    SETTLE_PAYOUT_ACCOUNT_NOT_READY(
            ErrorCategory.BUSINESS_RULE, "The seller has not finished setting up their payout account.");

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
