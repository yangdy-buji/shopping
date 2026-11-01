package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.settlement.api.SettlementError;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 记账规则（资金与结算 §5，迭代 2 账本最小版，决定 #3：付款只记合同负债，转收入留迭代 3）。纯函数，借贷平衡由 {@link Journal} 校验。
 *
 * <ul>
 *   <li>PayFlowRecorded（现金侧）：COLLECT 借 PLATFORM_CLEARING:{渠道} / 贷 BUYER_RECEIPT_SUSPENSE；FEE 借 CHANNEL_FEE / 贷 PLATFORM_CLEARING；
 *       REFUND 借 REFUND_SUSPENSE / 贷 PLATFORM_CLEARING（退款不冲回手续费）。凭证 bizType = PAY / FEE / REFUND，bizNo = 父单号（退款为退款单号）
 *   <li>OrderPaid（业务侧，按子单，一期自营）：借 BUYER_RECEIPT_SUSPENSE（实付）；贷 SALES_TAX_PAYABLE（TAX + REGULATORY_FEE）、
 *       DEFERRED_REVENUE（其余组件：商品与运费扣除全部优惠后的净额）；赔付券（COUPON 且 purpose = COMPENSATION）不冲减收入，
 *       另借 COMPENSATION_COUPON_LIABILITY。明细之和须等于 payAmount，否则 SETTLE_EVENT_AMOUNT_MISMATCH。凭证 bizType = PAY，bizNo = 子单号
 * </ul>
 * 金额为 0 的分录不写。PayFlowRecorded 的 DISPUTE / DISPUTE_REVERSAL / PAYOUT 随迭代 3 记账，本迭代返回空（不生成凭证）。
 */
public final class PostingRules {

    public static final String PLATFORM_CLEARING = "PLATFORM_CLEARING";
    public static final String BUYER_RECEIPT_SUSPENSE = "BUYER_RECEIPT_SUSPENSE";
    public static final String REFUND_SUSPENSE = "REFUND_SUSPENSE";
    public static final String CHANNEL_FEE = "CHANNEL_FEE";
    public static final String SALES_TAX_PAYABLE = "SALES_TAX_PAYABLE";
    public static final String DEFERRED_REVENUE = "DEFERRED_REVENUE";
    public static final String COMPENSATION_COUPON_LIABILITY = "COMPENSATION_COUPON_LIABILITY";

    private PostingRules() {}

    public static String clearing(String provider) {
        return PLATFORM_CLEARING + ":" + (provider == null ? "UNKNOWN" : provider.toUpperCase(Locale.ROOT));
    }

    /** @return 凭证；不需要记账的流水类型返回 null */
    public static Journal forPayFlow(PayFlowRecorded e) {
        String clearing = clearing(e.provider());
        Money a = e.amount();
        return switch (e.type()) {
            case "COLLECT" ->
                Journal.of(
                        "PAY",
                        e.parentOrderNo() != null ? e.parentOrderNo() : e.payNo(),
                        e.eventId(),
                        e.occurredAt(),
                        List.of(Posting.debit(clearing, a), Posting.credit(BUYER_RECEIPT_SUSPENSE, a)));
            case "FEE" ->
                Journal.of(
                        "FEE",
                        e.parentOrderNo() != null ? e.parentOrderNo() : e.flowNo(),
                        e.eventId(),
                        e.occurredAt(),
                        List.of(Posting.debit(CHANNEL_FEE, a), Posting.credit(clearing, a)));
            case "REFUND" ->
                Journal.of(
                        "REFUND",
                        e.refBizNo() != null ? e.refBizNo() : e.flowNo(),
                        e.eventId(),
                        e.occurredAt(),
                        List.of(Posting.debit(REFUND_SUSPENSE, a), Posting.credit(clearing, a)));
            default -> null;
        };
    }

    public static Journal forOrderPaid(OrderPaid e) {
        Money pay = e.payAmount();
        Money zero = Money.zero(pay.currency());
        Money tax = zero;
        Money deferred = zero;
        Money compensation = zero;
        Money sum = zero;
        for (OrderPaid.AmountDetailBrief d :
                e.details() == null ? List.<OrderPaid.AmountDetailBrief>of() : e.details()) {
            Money m = d.amount();
            sum = sum.plus(m);
            if ("TAX".equals(d.component()) || "REGULATORY_FEE".equals(d.component())) {
                tax = tax.plus(m);
            } else if ("COUPON".equals(d.component()) && "COMPENSATION".equals(d.purpose())) {
                // 赔付券不属于对本单的折扣：收入按原价，券面额冲减赔付券负债
                compensation = compensation.plus(m.negate());
            } else {
                deferred = deferred.plus(m);
            }
        }
        if (sum.compareTo(pay) != 0) {
            throw new BizException(
                    SettlementError.SETTLE_EVENT_AMOUNT_MISMATCH,
                    "order " + e.bizNo() + " details " + sum.toPlainString() + " != payAmount " + pay.toPlainString());
        }
        List<Posting> ps = new ArrayList<>();
        ps.add(Posting.debit(BUYER_RECEIPT_SUSPENSE, pay));
        ps.add(Posting.debit(COMPENSATION_COUPON_LIABILITY, compensation));
        ps.add(Posting.credit(SALES_TAX_PAYABLE, tax));
        ps.add(Posting.credit(DEFERRED_REVENUE, deferred));
        return Journal.of("PAY", e.bizNo(), e.eventId(), e.occurredAt(), ps);
    }
}
