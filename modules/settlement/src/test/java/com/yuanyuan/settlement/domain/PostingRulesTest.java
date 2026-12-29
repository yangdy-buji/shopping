package com.yuanyuan.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.trade.OrderPaid;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 记账规则（资金与结算 §5 示例口径；决定 #3 付款记合同负债）。 */
class PostingRulesTest {

    static PayFlowRecorded flow(String type, String amount) {
        return new PayFlowRecorded(
                "e-" + type,
                "FL1",
                Instant.EPOCH,
                "FL1",
                type,
                "COLLECT".equals(type) ? 1 : -1,
                Money.usd(amount),
                "stripe",
                "ch_1",
                null,
                "PAY1",
                "PO1",
                "REFUND".equals(type) ? "REFUND" : "PAY",
                "RF1",
                "self.vsmall.2c");
    }

    static OrderPaid.AmountDetailBrief d(String component, String amount, String purpose) {
        return new OrderPaid.AmountDetailBrief(1L, component, "", "PLATFORM", purpose, Money.usd(amount));
    }

    static OrderPaid paid(List<OrderPaid.AmountDetailBrief> details, String pay) {
        return new OrderPaid(
                "e-paid",
                "PO1-1",
                Instant.EPOCH,
                "PO1",
                1,
                42L,
                1L,
                FulfillmentType.PHYSICAL,
                "PAY1",
                "ch_1",
                Money.usd(pay),
                Instant.EPOCH,
                details,
                List.of(),
                Money.usd(pay),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                false,
                true,
                true,
                1,
                false,
                CooperationMode.SELF,
                "self.vsmall.2c");
    }

    @Test
    void cashSide() {
        Journal collect = PostingRules.forPayFlow(flow("COLLECT", "109.59"));
        assertThat(collect.bizType()).isEqualTo("PAY");
        assertThat(collect.bizNo()).isEqualTo("PO1");
        assertThat(collect.postings())
                .containsExactly(
                        new Posting("PLATFORM_CLEARING:STRIPE", "D", Money.usd("109.59")),
                        new Posting("BUYER_RECEIPT_SUSPENSE", "C", Money.usd("109.59")));
        assertThat(PostingRules.forPayFlow(flow("FEE", "3.48")).postings())
                .containsExactly(
                        new Posting("CHANNEL_FEE", "D", Money.usd("3.48")),
                        new Posting("PLATFORM_CLEARING:STRIPE", "C", Money.usd("3.48")));
        Journal refund = PostingRules.forPayFlow(flow("REFUND", "10.99"));
        assertThat(refund.bizNo()).isEqualTo("RF1");
        assertThat(refund.postings()).first().isEqualTo(new Posting("REFUND_SUSPENSE", "D", Money.usd("10.99")));
        assertThat(PostingRules.forPayFlow(flow("PAYOUT", "1.00")).postings())
                .containsExactly(
                        new Posting("PLATFORM_BANK", "D", Money.usd("1.00")),
                        new Posting("PLATFORM_CLEARING:STRIPE", "C", Money.usd("1.00")));
        assertThat(PostingRules.clearing(null)).isEqualTo("PLATFORM_CLEARING:UNKNOWN");
    }

    /** 线下退款（provider = offline，变更 iteration-4 #362）从银行账户出：借 REFUND_SUSPENSE 贷 PLATFORM_BANK。 */
    @Test
    void offlineRefundCreditsBank() {
        PayFlowRecorded f = new PayFlowRecorded(
                "e-off",
                "FL2",
                Instant.EPOCH,
                "FL2",
                "REFUND",
                -1,
                Money.usd("10.99"),
                "offline",
                "RF9",
                null,
                "PAY1",
                "PO1",
                "REFUND",
                "RF9",
                "self.vsmall.2c");
        assertThat(PostingRules.forPayFlow(f).postings())
                .containsExactly(
                        new Posting("REFUND_SUSPENSE", "D", Money.usd("10.99")),
                        new Posting("PLATFORM_BANK", "C", Money.usd("10.99")));
    }

    @Test
    void selfOperatedOrderPaidCreditsDeferredRevenueAndTax() {
        Journal j = PostingRules.forOrderPaid(paid(
                List.of(
                        d("ITEM_PRICE", "79.98", null),
                        d("ORDER_PROMO", "-5.00", null),
                        d("FREIGHT", "5.99", null),
                        d("SHIPPING_PROMO", "-5.99", null),
                        d("TAX", "6.19", null),
                        d("REGULATORY_FEE", "0.28", null)),
                "81.45"));
        assertThat(j.bizNo()).isEqualTo("PO1-1");
        assertThat(j.postings())
                .containsExactly(
                        new Posting("BUYER_RECEIPT_SUSPENSE", "D", Money.usd("81.45")),
                        new Posting("SALES_TAX_PAYABLE", "C", Money.usd("6.47")),
                        new Posting("DEFERRED_REVENUE", "C", Money.usd("74.98")));
    }

    @Test
    void compensationCouponDoesNotReduceRevenue() {
        Journal j = PostingRules.forOrderPaid(paid(
                List.of(d("ITEM_PRICE", "50.00", null), d("COUPON", "-20.00", "COMPENSATION"), d("TAX", "4.00", null)),
                "34.00"));
        assertThat(j.postings())
                .containsExactly(
                        new Posting("BUYER_RECEIPT_SUSPENSE", "D", Money.usd("34.00")),
                        new Posting("COMPENSATION_COUPON_LIABILITY", "D", Money.usd("20.00")),
                        new Posting("SALES_TAX_PAYABLE", "C", Money.usd("4.00")),
                        new Posting("DEFERRED_REVENUE", "C", Money.usd("50.00")));
    }

    /** 赠品单独成组的子单：原价与等额 GIFT_PROMO 相抵、实付 0，不出凭证（此前 Journal.of 去 0 后为空抛 SETTLE_LEDGER_UNBALANCED）。 */
    @Test
    void zeroGiftOrderPaidPostsNothing() {
        assertThat(PostingRules.forOrderPaid(
                        paid(List.of(d("ITEM_PRICE", "5.00", null), d("GIFT_PROMO", "-5.00", null)), "0.00")))
                .isNull();
    }

    @Test
    void mismatchedDetailsAndUnbalancedJournalsAreRejected() {
        assertThatThrownBy(() -> PostingRules.forOrderPaid(paid(List.of(d("ITEM_PRICE", "10.00", null)), "11.00")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("SETTLE_EVENT_AMOUNT_MISMATCH");
        assertThatThrownBy(() -> Journal.of(
                        "PAY",
                        "X",
                        "e",
                        Instant.EPOCH,
                        List.of(Posting.debit("A", Money.usd("1.00")), Posting.credit("B", Money.usd("2.00")))))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("SETTLE_LEDGER_UNBALANCED");
        assertThatThrownBy(() -> Journal.of("PAY", "X", "e", Instant.EPOCH, List.of(Posting.debit("A", Money.zero()))))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("SETTLE_LEDGER_UNBALANCED");
    }

    @Test
    void negativeAmountsFlipDirection() {
        assertThat(Posting.debit("A", Money.usd("-1.00"))).isEqualTo(new Posting("A", "C", Money.usd("1.00")));
        assertThat(Posting.credit("A", Money.usd("-1.00"))).isEqualTo(new Posting("A", "D", Money.usd("1.00")));
    }
}
