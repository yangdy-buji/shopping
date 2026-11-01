package com.yuanyuan.settlement.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 账本只读查询（资金与结算 §7“LedgerQueryApi”：报表导出科目余额与分录汇总）。调用方：web-admin（报表模块导出按 §7 也要读，但调用矩阵未给 report → settlement，见变更 #31）。
 * 迭代 2 账本最小版（决定 #3）：记账完全由事件驱动——PayFlowRecorded（现金侧：收款 借 PLATFORM_CLEARING / 贷 BUYER_RECEIPT_SUSPENSE，手续费）
 * 与 OrderPaid（业务侧：借 BUYER_RECEIPT_SUSPENSE / 贷 SALES_TAX_PAYABLE（税与州规定费用）、DEFERRED_REVENUE（扣除优惠后的商品与运费净额），按子单）；
 * 凭证以来源事件 eventId 幂等，只追加不修改。本接口供退出演示“订单金额、税额与账本合同负债逐笔一致”核对与日终核对。
 * 迭代 3（切片 4）仍完全事件驱动、不新增写接口：OrderShipped（默认，发货时转收入）或 OrderDelivered（sys_config 切换为签收时，用户决定 #2）借 DEFERRED_REVENUE 贷 SELF_REVENUE；
 * AftersaleRefunded（未转收入冲 DEFERRED_REVENUE、已转收入冲 SELF_REVENUE，以本模块凭证判定，税冲 SALES_TAX_PAYABLE，面单费冲 SELF_LOGISTICS_COST）与 PayFlowRecorded（REFUND）；
 * OrderAdjustmentRefunded（改地址差额）；ShippingLabelCharged（SELF_LOGISTICS_COST / LOGISTICS_PAYABLE）；CompensationPaid（COMPENSATION_EXPENSE / COMPENSATION_COUPON_LIABILITY）。
 * 追加只读 revenueRecognition 供退出演示与订单详情核对（变更 iteration-3 #31）。SellerSettlementApi / OpsSettlementApi 为二期。
 */
public interface LedgerQueryApi {

    /** 按业务单查凭证（如 bizType = PAY、bizNo = 子单号 / 父单号；或来源流水号），含分录。 */
    List<JournalView> journalsByBiz(String bizType, String bizNo);

    /** 截至 asOf（含）的科目余额；accountPrefix 为空表示全部科目，如 "DEFERRED_REVENUE"、"SELLER_PENDING:"。 */
    List<AccountBalanceView> balances(Instant asOf, String accountPrefix);

    /** 按业务日（America/Los_Angeles）汇总分录发生额；借贷不平时抛 SETTLE_LEDGER_UNBALANCED 并告警。 */
    List<AccountBalanceView> dailySummary(LocalDate businessDay);

    /**
     * @param bizType PAY / REFUND / TRANSFER / REVERSAL / DISPUTE / FEE / ADJUSTMENT / TAX_REMIT / COMPENSATION / PENALTY / DEPOSIT / PAYOUT / BAD_DEBT
     * @param reversalOfJournalNo 冲正凭证指向被冲正的凭证，否则为空串
     */
    record JournalView(
            String journalNo,
            String bizType,
            String bizNo,
            String sourceEventId,
            String reversalOfJournalNo,
            Instant occurredAt,
            List<PostingView> postings) {}

    /**
     * @param accountCode 如 DEFERRED_REVENUE、SELLER_PENDING:1024
     * @param direction D 借 / C 贷
     * @param amount 正数
     */
    record PostingView(String accountCode, String direction, Money amount) {}

    /** debit / credit 为发生额（或截至时点的累计），balance = debit − credit。 */
    record AccountBalanceView(String accountCode, Money debit, Money credit, Money balance) {}

    /**
     * 子单的收入确认核对（迭代 3 追加，default 方法由切片 4 实现）：合同负债入账、已转收入、已冲减（退款）与确认时点；该子单无凭证返回 null。
     */
    default RevenueRecognitionView revenueRecognition(String orderNo) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /**
     * @param deferredBooked 付款时贷记 DEFERRED_REVENUE 的净额
     * @param recognized 已转 SELF_REVENUE 的金额
     * @param refundedBeforeRecognition 确认前退款冲减的合同负债
     * @param refundedAfterRecognition 确认后退款冲减的收入
     * @param deferredBalance 剩余合同负债（未确认 − 已冲减）
     * @param point 本子单采用的确认时点（按事件发生时的 sys_config 取值留存）
     */
    record RevenueRecognitionView(
            String orderNo,
            long sellerId,
            Money deferredBooked,
            Money recognized,
            Money refundedBeforeRecognition,
            Money refundedAfterRecognition,
            Money deferredBalance,
            RecognitionPoint point,
            Instant recognizedAt) {}
}
