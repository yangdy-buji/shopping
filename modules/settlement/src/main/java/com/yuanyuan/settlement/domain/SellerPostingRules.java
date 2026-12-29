package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.trade.OrderPaid;
import java.time.Instant;
import java.util.List;

/**
 * 第三方商家的记账规则（资金与结算 §5，多商家，变更 iteration-5 #1063）。
 *
 * <ul>
 *   <li>平台入驻（{@link CooperationMode#MARKETPLACE}）：货款是代收，付款时贷 SELLER_PENDING:{商家}（商家应得）与 COMMISSION_INCOME，不进合同负债与自营收入；
 *       平台出资的优惠记 MARKETING_EXPENSE；退款按拆分反向
 *   <li>联营（{@link CooperationMode#CONSIGNMENT}）：收入与自营相同（{@link PostingRules}），确认收入时另把应付商家的钱记成本：
 *       借 CONSIGNMENT_COGS 贷 SELLER_PENDING:{商家}，之后的退款冲减
 * </ul>
 */
public final class SellerPostingRules {

    /** 商家待结算（应付商家），按商家分子科目。 */
    public static final String SELLER_PENDING = "SELLER_PENDING";

    public static final String COMMISSION_INCOME = "COMMISSION_INCOME";

    /** 平台入驻商家订单里平台出资的优惠；自营优惠冲减收入，不记本科目。 */
    public static final String MARKETING_EXPENSE = "MARKETING_EXPENSE";

    /** 联营销售成本：应付商家的货款（货款 − 扣点）。 */
    public static final String CONSIGNMENT_COGS = "CONSIGNMENT_COGS";

    /** 商家人工调账：补给商家借本科目，向商家收取贷本科目（#1064）。 */
    public static final String SELLER_ADJUSTMENT = "SELLER_ADJUSTMENT";

    private SellerPostingRules() {}

    /** 线下付款给商家：借 SELLER_PENDING:{商家} 贷 PLATFORM_BANK。 */
    public static Journal forBillPaid(String billNo, long sellerId, Instant at, Money net) {
        return Journal.of(
                "TRANSFER",
                billNo,
                "settlement:bill-paid:" + billNo,
                at,
                List.of(Posting.debit(pending(sellerId), net), Posting.credit(PostingRules.PLATFORM_BANK, net)));
    }

    /** 经渠道转给商家：借 SELLER_PENDING:{商家} 贷 PLATFORM_CLEARING:{渠道}；撤回（direction +1）反向。 */
    public static Journal forChannelTransfer(PayFlowRecorded e, long sellerId) {
        String clearing = PostingRules.clearing(e.provider());
        return Journal.of(
                "TRANSFER",
                e.refBizNo(),
                e.eventId(),
                e.occurredAt(),
                e.direction() < 0
                        ? List.of(Posting.debit(pending(sellerId), e.amount()), Posting.credit(clearing, e.amount()))
                        : List.of(Posting.debit(clearing, e.amount()), Posting.credit(pending(sellerId), e.amount())));
    }

    /** 调账通过：amount 正数补给商家，负数向商家收取（自动反向）。 */
    public static Journal forAdjustment(String adjustmentNo, long sellerId, Instant at, Money amount) {
        return Journal.of(
                "ADJUSTMENT",
                adjustmentNo,
                "settlement:adjustment:" + adjustmentNo,
                at,
                List.of(Posting.debit(SELLER_ADJUSTMENT, amount), Posting.credit(pending(sellerId), amount)));
    }

    public static String pending(long sellerId) {
        return SELLER_PENDING + ":" + sellerId;
    }

    /** 平台入驻订单的付款凭证；全零子单返回 null。明细合计由 {@link PostingRules#orderAmounts} 校验。 */
    public static Journal forOrderPaid(OrderPaid e, ClearingRules.Totals t) {
        PostingRules.OrderAmounts a = PostingRules.orderAmounts(e);
        if (a.allZero()) {
            return null;
        }
        return Journal.of(
                "PAY",
                e.bizNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(
                        Posting.debit(PostingRules.BUYER_RECEIPT_SUSPENSE, e.payAmount()),
                        Posting.debit(MARKETING_EXPENSE, t.platformSubsidy()),
                        Posting.debit(PostingRules.COMPENSATION_COUPON_LIABILITY, a.compensation()),
                        Posting.credit(PostingRules.SALES_TAX_PAYABLE, a.tax()),
                        Posting.credit(pending(e.sellerId()), t.sellerAmount()),
                        Posting.credit(COMMISSION_INCOME, t.commission())));
    }

    /**
     * 平台入驻订单的售后退款。
     *
     * @param refund 负向清分合计
     * @param deduction 归商家的扣款（正数），与退款冲减分开列示
     * @param giftForPlatform 扣款里归平台的赠品款
     */
    public static Journal forAftersaleRefunded(
            AftersaleRefunded e,
            PostingRules.RefundBreakdown b,
            ClearingRules.Totals refund,
            Money deduction,
            Money giftForPlatform) {
        List<Posting> ps = List.of(
                Posting.credit(pending(e.sellerId()), refund.sellerAmount()),
                Posting.credit(COMMISSION_INCOME, refund.commission()),
                Posting.debit(PostingRules.SALES_TAX_PAYABLE, b.tax()),
                Posting.debit(MARKETING_EXPENSE, refund.platformSubsidy()),
                Posting.credit(MARKETING_EXPENSE, giftForPlatform),
                Posting.credit(PostingRules.COMPENSATION_COUPON_LIABILITY, b.compensation()),
                Posting.credit(pending(e.sellerId()), deduction),
                Posting.credit(PostingRules.REFUND_SUSPENSE, b.refundTotal()));
        return journalOrNull("REFUND", e.orderNo(), e.eventId(), e.occurredAt(), ps);
    }

    /** 平台入驻订单的改地址差额退款。 */
    public static Journal forAdjustmentRefunded(
            String orderNo,
            long sellerId,
            String sourceEventId,
            Instant at,
            PostingRules.RefundBreakdown b,
            ClearingRules.Totals refund) {
        return journalOrNull(
                "ADJUSTMENT",
                orderNo,
                sourceEventId,
                at,
                List.of(
                        Posting.credit(pending(sellerId), refund.sellerAmount()),
                        Posting.credit(COMMISSION_INCOME, refund.commission()),
                        Posting.debit(PostingRules.SALES_TAX_PAYABLE, b.tax()),
                        Posting.debit(MARKETING_EXPENSE, refund.platformSubsidy()),
                        Posting.credit(PostingRules.REFUND_SUSPENSE, b.refundTotal())));
    }

    /**
     * 联营成本：借 CONSIGNMENT_COGS 贷 SELLER_PENDING:{商家}；退款使应付变少时为负数、自动反向。与收入凭证来自同一事件，来源号加后缀。
     */
    public static Journal forConsignmentCost(
            String orderNo, long sellerId, String sourceEventId, Instant at, Money delta) {
        return journalOrNull(
                PostingRules.COGS,
                orderNo,
                sourceEventId + ":cogs",
                at,
                List.of(Posting.debit(CONSIGNMENT_COGS, delta), Posting.credit(pending(sellerId), delta)));
    }

    /** 平台入驻订单拒付败诉且货未发出：商家不再应得，冲回的部分抵减拒付损失。 */
    public static Journal forDisputeCancel(
            String orderNo, long sellerId, String sourceEventId, Instant at, ClearingRules.Totals reversed) {
        return journalOrNull(
                "DISPUTE",
                orderNo,
                sourceEventId,
                at,
                List.of(
                        Posting.credit(pending(sellerId), reversed.sellerAmount()),
                        Posting.credit(COMMISSION_INCOME, reversed.commission()),
                        Posting.debit(MARKETING_EXPENSE, reversed.platformSubsidy()),
                        Posting.credit(
                                PostingRules.DISPUTE_LOSS,
                                reversed.platformSubsidy().minus(reversed.sellerIncome()))));
    }

    private static Journal journalOrNull(
            String bizType, String bizNo, String sourceEventId, Instant at, List<Posting> ps) {
        return ps.stream().allMatch(p -> p.amount().isZero())
                ? null
                : Journal.of(bizType, bizNo, sourceEventId, at, ps);
    }
}
