package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.report.domain.AmountRules.Diff;
import com.yuanyuan.report.domain.AmountRules.PaymentFacts;
import com.yuanyuan.report.domain.AmountRules.RefundFacts;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class AmountRulesTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static PaymentFacts paid(String payable) {
        BigDecimal p = d(payable);
        return new PaymentFacts("P1", p, "PAID", p, p, p, p, p, p);
    }

    @Test
    void consistentPaymentHasNoDifference() {
        assertThat(AmountRules.checkPayment(paid("109.59"))).isEmpty();
    }

    @Test
    void paymentDifferencesAreReportedPerCheck() {
        PaymentFacts f = new PaymentFacts(
                "P1", d("100.00"), "PAID", d("99.00"), d("100.00"), d("90.00"), d("110.00"), d("100.01"), d("100.00"));
        List<Diff> diffs = AmountRules.checkPayment(f);
        assertThat(diffs)
                .extracting(Diff::checkCode)
                .containsExactly(
                        AmountRules.PAY_ORDER_AMOUNT,
                        AmountRules.COLLECT_FLOW,
                        AmountRules.LEDGER_RECEIPT,
                        AmountRules.LEDGER_COLLECT);
        assertThat(diffs.get(0).diff()).isEqualByComparingTo("-1.00");
        assertThat(diffs.get(3).expected()).isEqualByComparingTo("110.00");
    }

    @Test
    void missingOrUnpaidPayOrderCountsAsZero() {
        PaymentFacts missing = new PaymentFacts("P2", d("10.00"), null, null, null, null, null, null, null);
        assertThat(AmountRules.checkPayment(missing))
                .extracting(Diff::checkCode)
                .containsExactly(
                        AmountRules.PAY_ORDER_AMOUNT,
                        AmountRules.PAID_AMOUNT,
                        AmountRules.COLLECT_FLOW,
                        AmountRules.LEDGER_RECEIPT);
        PaymentFacts waiting = new PaymentFacts(
                "P3", d("10.00"), "WAIT_PAY", d("10.00"), d("10.00"), d("10.00"), d("10.00"), d("10.00"), d("10.00"));
        assertThat(AmountRules.checkPayment(waiting))
                .extracting(Diff::checkCode)
                .containsExactly(AmountRules.PAID_AMOUNT);
    }

    @Test
    void aftersaleRefundSubtractsDeductions() {
        RefundFacts ok = new RefundFacts(
                "P1",
                "R1",
                "AFTERSALE",
                "ONLINE",
                d("10.99"),
                d("13.99"),
                d("3.00"),
                d("10.99"),
                d("10.99"),
                null,
                false);
        assertThat(AmountRules.checkRefund(ok)).isEmpty();
        RefundFacts bad = new RefundFacts(
                "P1", "R2", "AFTERSALE", "ONLINE", d("10.99"), d("10.99"), d("3.00"), d("0"), d("10.99"), null, false);
        assertThat(AmountRules.checkRefund(bad))
                .extracting(Diff::checkCode)
                .containsExactly(AmountRules.REFUND_LEDGER, AmountRules.REFUND_FLOW);
    }

    @Test
    void offlineRefundSkipsChannelAndLedgerChecks() {
        RefundFacts offline = new RefundFacts(
                "P1", "R3", "AFTERSALE", "OFFLINE", d("5.00"), d("5.00"), d("0"), d("0"), d("0"), null, false);
        assertThat(AmountRules.checkRefund(offline)).isEmpty();
    }

    @Test
    void duplicatePaymentRefundIsCheckedSeparately() {
        RefundFacts ok = new RefundFacts(
                "P1",
                "R4",
                "DUPLICATE_PAYMENT",
                "ONLINE",
                d("50.00"),
                d("0"),
                d("0"),
                d("50.00"),
                d("50.00"),
                d("50.00"),
                false);
        assertThat(AmountRules.checkRefund(ok)).isEmpty();
        RefundFacts paidTxn = new RefundFacts(
                "P1",
                "R5",
                "DUPLICATE_PAYMENT",
                "ONLINE",
                d("40.00"),
                d("0"),
                d("0"),
                d("40.00"),
                d("40.00"),
                d("50.00"),
                true);
        assertThat(AmountRules.checkRefund(paidTxn))
                .extracting(Diff::checkCode)
                .containsExactly(AmountRules.DUPLICATE_REFUND, AmountRules.DUPLICATE_REFUND_PAID_TXN);
    }

    @Test
    void suspenseNeedsToStayNonZeroAfterGrace() {
        assertThat(AmountRules.checkSuspense(d("0"), d("5"))).isEmpty();
        assertThat(AmountRules.checkSuspense(d("5"), d("0"))).isEmpty();
        assertThat(AmountRules.checkSuspense(null, null)).isEmpty();
        Diff diff = AmountRules.checkSuspense(d("5.00"), d("5.00")).orElseThrow();
        assertThat(diff.checkCode()).isEqualTo(AmountRules.LEDGER_SUSPENSE);
        assertThat(diff.parentOrderNo()).isEmpty();
        assertThat(diff.diff()).isEqualByComparingTo("5.00");
    }
}
