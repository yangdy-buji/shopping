package com.yuanyuan.invoice.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.invoice.domain.InvoicePlan.ActiveBlue;
import com.yuanyuan.invoice.domain.InvoicePlan.SourceLine;
import com.yuanyuan.invoice.domain.InvoicePlan.Step;
import com.yuanyuan.invoice.domain.InvoicePlan.Target;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class InvoicePlanTest {

    private static final String CODE = "1090511010000000000";
    private static final String FREIGHT_CODE = "3040408020000000000";
    private static final BigDecimal R13 = new BigDecimal("0.13");
    private static final BigDecimal R9 = new BigDecimal("0.09");

    private static SourceLine line(String net, String qty, String remaining) {
        return new SourceLine("T恤", CODE, new BigDecimal(qty), new BigDecimal(remaining), new BigDecimal(net), R13);
    }

    @Test
    void linesUseNetAmountAndRecomputedIncludedTax() {
        Target t = InvoicePlan.target(
                List.of(line("113.00", "2", "2"), line("0.00", "1", "0")), new BigDecimal("10.90"), R9, FREIGHT_CODE);
        assertThat(t.problem()).isNull();
        assertThat(t.lines()).hasSize(2);
        assertThat(t.lines().get(0).taxAmount()).isEqualByComparingTo("13.00");
        assertThat(t.lines().get(1).name()).isEqualTo(InvoicePlan.FREIGHT_NAME);
        assertThat(t.lines().get(1).taxCode()).isEqualTo(FREIGHT_CODE);
        assertThat(t.lines().get(1).taxAmount()).isEqualByComparingTo("0.90");
        assertThat(t.total()).isEqualByComparingTo("123.90");
        assertThat(t.totalTax()).isEqualByComparingTo("13.90");
    }

    @Test
    void partialRefundRecomputesTaxOnRemainingNetInsteadOfProRating() {
        // 原 3 件 99.99，退 1 件 33.33 后净额 66.66：税额 = 66.66 × 0.13 / 1.13 = 7.67（四舍五入），数量用未退的 2 件
        Target t = InvoicePlan.target(List.of(line("66.66", "3", "2")), BigDecimal.ZERO, null, "");
        assertThat(t.lines().get(0).quantity()).isEqualByComparingTo("2");
        assertThat(t.lines().get(0).taxAmount()).isEqualByComparingTo("7.67");
    }

    @Test
    void allowanceWithAllQuantityRefundedKeepsOriginalQuantity() {
        Target t = InvoicePlan.target(List.of(line("5.00", "1", "0")), BigDecimal.ZERO, null, "");
        assertThat(t.lines().get(0).quantity()).isEqualByComparingTo("1");
    }

    @Test
    void missingRateOrCodeIsAProblemNotAGuess() {
        assertThat(InvoicePlan.target(
                                List.of(new SourceLine(
                                        "x", CODE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TEN, null)),
                                BigDecimal.ZERO,
                                null,
                                "")
                        .problem())
                .isEqualTo(InvoicePlan.TAX_RATE_MISSING);
        assertThat(InvoicePlan.target(
                                List.of(new SourceLine("x", " ", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TEN, R13)),
                                BigDecimal.ZERO,
                                null,
                                "")
                        .problem())
                .isEqualTo(InvoicePlan.TAX_CODE_MISSING);
        assertThat(InvoicePlan.target(List.of(line("10", "1", "1")), BigDecimal.ONE, R9, "")
                        .problem())
                .isEqualTo(InvoicePlan.FREIGHT_TAX_CODE_MISSING);
        // 没有运费时不需要运费税码
        assertThat(InvoicePlan.target(List.of(line("10", "1", "1")), BigDecimal.ZERO, null, "")
                        .problem())
                .isNull();
    }

    @Test
    void longTitlesAreCut() {
        String title = "长".repeat(120);
        Target t = InvoicePlan.target(
                List.of(new SourceLine(title, CODE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TEN, R13)),
                BigDecimal.ZERO,
                null,
                "");
        assertThat(t.lines().get(0).name()).hasSize(InvoicePlan.NAME_MAX);
    }

    private static Target target(String total) {
        return InvoicePlan.target(List.of(line(total, "1", "1")), BigDecimal.ZERO, null, "");
    }

    private static final Target EMPTY = InvoicePlan.target(List.of(), BigDecimal.ZERO, null, "");

    @Test
    void waitsUntilCompleted() {
        assertThat(InvoicePlan.decide(false, false, null, 1, target("10")).step())
                .isEqualTo(Step.WAIT);
        assertThat(InvoicePlan.decide(true, false, null, 1, target("10")).step())
                .isEqualTo(Step.ISSUE);
    }

    @Test
    void matchedWhenAmountAndTitleAgree() {
        assertThat(InvoicePlan.decide(true, false, new ActiveBlue(new BigDecimal("10.00"), 1), 1, target("10"))
                        .step())
                .isEqualTo(Step.MATCHED);
    }

    @Test
    void refundOrTitleChangeReversesFirst() {
        var refund = InvoicePlan.decide(true, false, new ActiveBlue(new BigDecimal("10"), 1), 1, target("6"));
        assertThat(refund.step()).isEqualTo(Step.RED);
        assertThat(refund.reason()).isEqualTo("RETURN");
        var retitle = InvoicePlan.decide(true, false, new ActiveBlue(new BigDecimal("10"), 1), 2, target("10"));
        assertThat(retitle.step()).isEqualTo(Step.RED);
        assertThat(retitle.reason()).isEqualTo("WRONG_ISSUE");
        // 全额退款：冲掉蓝票，之后无需再开
        assertThat(InvoicePlan.decide(true, false, new ActiveBlue(new BigDecimal("10"), 1), 1, EMPTY)
                        .step())
                .isEqualTo(Step.RED);
        assertThat(InvoicePlan.decide(true, false, null, 1, EMPTY).step()).isEqualTo(Step.CANCEL);
    }

    @Test
    void closedOrderWithoutInvoiceIsCanceled() {
        assertThat(InvoicePlan.decide(false, true, null, 1, EMPTY).step()).isEqualTo(Step.CANCEL);
        // 未完成、全额退款前：等
        assertThat(InvoicePlan.decide(false, false, null, 1, EMPTY).step()).isEqualTo(Step.WAIT);
    }

    @Test
    void configurationProblemFailsWithoutTouchingIssuedInvoice() {
        Target broken = InvoicePlan.target(List.of(line("10", "1", "1")), BigDecimal.ONE, R9, "");
        var d = InvoicePlan.decide(true, false, new ActiveBlue(new BigDecimal("10"), 1), 1, broken);
        assertThat(d.step()).isEqualTo(Step.FAIL);
        assertThat(d.reason()).isEqualTo(InvoicePlan.FREIGHT_TAX_CODE_MISSING);
        assertThat(InvoicePlan.decide(true, false, null, 1, broken).step()).isEqualTo(Step.FAIL);
    }

    @Test
    void sellerInvoicesNeedNoTaxCodeAndSkipRefundedLines() {
        Target t = InvoicePlan.sellerTarget(
                List.of(
                        new SourceLine("茶壶", null, new BigDecimal("2"), BigDecimal.ONE, new BigDecimal("20.00"), null),
                        line("0.00", "1", "0")),
                new BigDecimal("8.00"));
        assertThat(t.problem()).isNull();
        assertThat(t.total()).isEqualByComparingTo("28.00");
        assertThat(t.lines()).extracting(InvoicePlan.Line::name).containsExactly("茶壶", InvoicePlan.FREIGHT_NAME);
        assertThat(t.lines().getFirst().quantity()).isEqualByComparingTo("1");
    }
}
