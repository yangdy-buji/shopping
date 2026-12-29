package com.yuanyuan.settlement.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 运营后台的商家结算操作（资金与结算 §7，iteration-5 #1064）。调用方：web-admin，由调用方在同一事务里记审计。 */
public interface OpsSettlementApi {

    // ---- 扣点规则 ----

    /** 全部规则，含历史版本；按层级、对象、版本倒序。 */
    List<CommissionRuleView> commissionRules();

    /** 新增版本，自生效时间起接替同一对象的旧版本；已付款订单的扣点不变。 */
    CommissionRuleView saveCommissionRule(CommissionRuleCommand cmd);

    /** 停用：已生效的立即到期，未生效的作废；平台默认规则不能停用。 */
    void retireCommissionRule(long ruleId);

    /**
     * @param scopeType PLATFORM / CATEGORY / SELLER / OFFER
     * @param scopeId PLATFORM 填 0
     * @param rate 0.1000 = 10%，须小于 1
     * @param effectiveFrom 空为立即
     */
    record CommissionRuleCommand(
            String scopeType,
            long scopeId,
            BigDecimal rate,
            BigDecimal minFee,
            boolean includeFreight,
            Instant effectiveFrom,
            long operatorId) {}

    /** @param state CURRENT 生效中 / SCHEDULED 待生效 / ENDED 已失效 */
    record CommissionRuleView(
            long id,
            String scopeType,
            long scopeId,
            BigDecimal rate,
            BigDecimal minFee,
            boolean includeFreight,
            int version,
            String state,
            Instant effectiveFrom,
            Instant effectiveTo,
            Instant createdAt) {}

    // ---- 出账与付款 ----

    /** 有清分的全部第三方商家的余额。 */
    List<SellerSettlementApi.BalanceView> balances();

    /** @param sellerId 空为全部商家；@param status 空为全部 */
    PageResult<SellerSettlementApi.BillView> bills(Long sellerId, String status, PageQuery page);

    /** 立即为该商家出账（到现在为止可放款的）；没有可付的抛 {@link SettlementError#SETTLE_BILL_EMPTY}。 */
    SellerSettlementApi.BillView createBill(long sellerId, long operatorId);

    /** 登记线下付款并记账；单里有订单被暂停时抛 {@link SettlementError#SETTLE_BILL_ON_HOLD}。 */
    SellerSettlementApi.BillView payBill(String billNo, LocalDate paidOn, String reference, long operatorId);

    /** 作废待付款的结算单，清分退回待结算。 */
    SellerSettlementApi.BillView voidBill(String billNo, String reason, long operatorId);

    // ---- 暂停与调账 ----

    List<SellerSettlementApi.HoldView> holds(Long sellerId);

    /** 手动解除暂停（如拒付败诉、已决定由平台承担）。 */
    void releaseHold(String holdType, String refNo, String reason, long operatorId);

    /**
     * 拒付败诉由商家承担（#1069）：按各子单分到的金额冲回商家货款（佣金同比例退），并解除暂停；货款已付的从下一张结算单扣。
     * 还没败诉抛 {@link SettlementError#SETTLE_DISPUTE_NOT_LOST}。
     *
     * @return 向各商家收取的金额，正数
     */
    List<DisputeCharge> chargeDispute(String disputeNo, String reason, long operatorId);

    record DisputeCharge(long sellerId, String orderNo, Money amount) {}

    PageResult<AdjustmentView> adjustments(Long sellerId, PageQuery page);

    /** 发起调账，另一人复核后才生效。amount 正数补给商家，负数向商家收取。 */
    AdjustmentView createAdjustment(long sellerId, Money amount, String reason, long operatorId);

    /** 复核；复核人须与发起人不同。通过后记账并进入下一张结算单。 */
    AdjustmentView reviewAdjustment(String adjustmentNo, boolean approved, long reviewerId);

    /** @param status PENDING_APPROVAL / APPROVED / REJECTED */
    record AdjustmentView(
            String adjustmentNo,
            long sellerId,
            Money amount,
            String reason,
            String status,
            long createdBy,
            Long reviewedBy,
            Instant createdAt) {}
}
