package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.report.api.FinanceReportApi.CrossCheck;
import com.yuanyuan.report.api.FinanceReportApi.DailyRevenueReport;
import com.yuanyuan.report.api.FinanceReportApi.DailyRevenueRow;
import com.yuanyuan.report.api.FinanceReportApi.Granularity;
import com.yuanyuan.report.api.FinanceReportApi.LedgerBalanceReport;
import com.yuanyuan.report.api.FinanceReportApi.SalesTaxReport;
import com.yuanyuan.report.api.FinanceReportApi.SalesTaxRow;
import com.yuanyuan.report.domain.FinanceRows.AccountTotal;
import com.yuanyuan.report.domain.FinanceRows.OrderTotals;
import com.yuanyuan.report.domain.FinanceRows.PostingLine;
import com.yuanyuan.report.domain.FinanceRows.RecalcLine;
import com.yuanyuan.report.domain.FinanceRows.RefundPaid;
import com.yuanyuan.report.domain.FinanceRows.TaxLine;
import com.yuanyuan.report.domain.FinanceRows.TaxRefundLine;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 财务报表口径：按州销售税、按日收入与退款、账本科目余额（金额取自资金与结算 §5 的自营示例）。 */
class FinanceReportsTest {

    static final LocalDate D1 = LocalDate.of(2026, 12, 10);
    static final LocalDate D2 = LocalDate.of(2026, 12, 11);
    /** 洛杉矶 12-10 10:00 与 12-11 10:00。 */
    static final Instant T1 = Instant.parse("2026-12-10T18:00:00Z");

    static final Instant T2 = Instant.parse("2026-12-11T18:00:00Z");

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static Money usd(String v) {
        return Money.usd(v);
    }

    static PostingLine p(Instant at, String biz, String account, String dir, String amount) {
        return new PostingLine(at, biz, account, dir, d(amount));
    }

    static List<PostingLine> postings() {
        return new ArrayList<>(List.of(
                p(T1, "PAY", "PLATFORM_CLEARING:STRIPE", "D", "86.73"),
                p(T1, "PAY", "BUYER_RECEIPT_SUSPENSE", "C", "86.73"),
                p(T1, "PAY", "BUYER_RECEIPT_SUSPENSE", "D", "86.73"),
                p(T1, "PAY", "DEFERRED_REVENUE", "C", "79.98"),
                p(T1, "PAY", "SALES_TAX_PAYABLE", "C", "6.75"),
                p(T2, "REVENUE", "DEFERRED_REVENUE", "D", "79.98"),
                p(T2, "REVENUE", "SELF_REVENUE", "C", "79.98"),
                p(T2, "REFUND", "SELF_REVENUE", "D", "12.61"),
                p(T2, "REFUND", "SALES_TAX_PAYABLE", "D", "1.03"),
                p(T2, "REFUND", "REFUND_SUSPENSE", "C", "13.64"),
                p(T2, "REFUND", "REFUND_SUSPENSE", "D", "13.64"),
                p(T2, "REFUND", "PLATFORM_CLEARING:STRIPE", "C", "13.64"),
                p(T2, "LOGISTICS", "SELF_LOGISTICS_COST", "D", "7.00"),
                p(T2, "LOGISTICS", "LOGISTICS_PAYABLE", "C", "7.00")));
    }

    @Test
    void salesTaxByStateMonthly() {
        SalesTaxReport r = FinanceReports.salesTax(
                D1,
                D2,
                Granularity.MONTH,
                List.of(
                        new TaxLine("A", "CO", T1, true, 11, d("74.98"), null, null),
                        new TaxLine("A", "CO", T1, true, 11, d("6.00"), d("0"), d("74.98")),
                        new TaxLine("A", "CO", T1, true, 0, d("0.47"), d("0.28"), d("5.00")),
                        new TaxLine("B", "OR", T1, false, 21, d("0"), d("0"), d("20.00"))),
                List.of(new TaxRefundLine("CO", T2, d("1.03"), d("0"), d("12.61"))),
                List.of(new RecalcLine("CO", T1, "PENDING", null), new RecalcLine("OR", T1, "COMMITTED", d("0.50"))),
                postings());
        // 第一组含一条 fee / net 为空的行（按 0 计，不影响结果行数）；第二组为真实口径
        SalesTaxReport real = FinanceReports.salesTax(
                D1,
                D2,
                Granularity.MONTH,
                List.of(
                        new TaxLine("A", "CO", T1, true, 11, d("6.00"), d("0"), d("74.98")),
                        new TaxLine("A", "CO", T1, true, 0, d("0.47"), d("0.28"), d("5.00")),
                        new TaxLine("B", "OR", T1, false, 21, d("0"), d("0"), d("20.00"))),
                List.of(new TaxRefundLine("CO", T2, d("1.03"), d("0"), d("12.61"))),
                List.of(new RecalcLine("CO", T1, "PENDING", null), new RecalcLine("OR", T1, "COMMITTED", d("0.50"))),
                postings());
        assertThat(r.rows()).hasSize(2);
        assertThat(real.rows()).hasSize(2);
        SalesTaxRow co = real.rows().get(0);
        assertThat(co.period()).isEqualTo("2026-12");
        assertThat(co.state()).isEqualTo("CO");
        assertThat(co.orders()).isEqualTo(1);
        assertThat(co.taxableSales()).isEqualTo(usd("79.98"));
        assertThat(co.exemptSales()).isEqualTo(usd("0"));
        assertThat(co.taxCollected()).isEqualTo(usd("6.47"));
        assertThat(co.regulatoryFee()).isEqualTo(usd("0.28"));
        assertThat(co.taxRefunded()).isEqualTo(usd("1.03"));
        assertThat(co.netTax()).isEqualTo(usd("5.72"));
        assertThat(co.estimatedOrders()).isEqualTo(1);
        assertThat(co.recalcPending()).isEqualTo(1);
        SalesTaxRow or = real.rows().get(1);
        assertThat(or.state()).isEqualTo("OR");
        assertThat(or.exemptSales()).isEqualTo(usd("20.00"));
        assertThat(or.taxableSales()).isEqualTo(usd("0"));
        assertThat(or.recalcDifference()).isEqualTo(usd("0.50"));
        assertThat(real.checks()).allMatch(CrossCheck::matched);
        assertThat(real.checks().get(0).ledgerSide()).isEqualTo(usd("6.75"));
        assertThat(real.checks().get(1).orderSide()).isEqualTo(usd("1.03"));
    }

    @Test
    void salesTaxDailyAndMismatchDetected() {
        List<PostingLine> ps = postings();
        ps.removeIf(x -> "REFUND".equals(x.bizType()) && "SALES_TAX_PAYABLE".equals(x.accountCode()));
        SalesTaxReport r = FinanceReports.salesTax(
                D1,
                D2,
                Granularity.DAY,
                List.of(new TaxLine("A", null, T1, false, 11, d("6.00"), d("0"), d("74.98"))),
                List.of(new TaxRefundLine("CO", T2, d("1.03"), d("0"), d("12.61"))),
                List.of(),
                ps);
        assertThat(r.rows()).extracting(SalesTaxRow::period).containsExactly("2026-12-10", "2026-12-11");
        assertThat(r.rows().get(0).state()).isEmpty();
        CrossCheck refund = r.checks().get(1);
        assertThat(refund.matched()).isFalse();
        assertThat(refund.difference()).isEqualTo(usd("-1.03"));
        assertThat(r.checks().get(0).matched()).isFalse();
    }

    @Test
    void dailyRevenueFollowsTheLedger() {
        DailyRevenueReport r = FinanceReports.dailyRevenue(
                D1,
                D2,
                List.of(
                        new OrderTotals(
                                T1, d("86.73"), d("74.98"), d("0"), d("5.00"), d("0"), d("6.47"), d("0.28"), d("0")),
                        new OrderTotals(
                                Instant.parse("2026-12-20T18:00:00Z"),
                                d("1"),
                                d("1"),
                                d("0"),
                                d("0"),
                                d("0"),
                                d("0"),
                                d("0"),
                                d("0"))),
                postings(),
                List.of(
                        new RefundPaid(T2, "AFTERSALE", "ONLINE", d("13.64")),
                        new RefundPaid(T2, "AFTERSALE", "OFFLINE", d("2.00"))),
                d("10.00"));
        assertThat(r.rows()).hasSize(2);
        DailyRevenueRow day1 = r.rows().get(0);
        assertThat(day1.paidOrders()).isEqualTo(1);
        assertThat(day1.itemSales()).isEqualTo(usd("74.98"));
        assertThat(day1.taxCollected()).isEqualTo(usd("6.75"));
        assertThat(day1.orderPayAmount()).isEqualTo(usd("86.73"));
        assertThat(day1.deferredBooked()).isEqualTo(usd("79.98"));
        assertThat(day1.deferredOpening()).isEqualTo(usd("10.00"));
        assertThat(day1.deferredClosing()).isEqualTo(usd("89.98"));
        DailyRevenueRow day2 = r.rows().get(1);
        assertThat(day2.revenueRecognized()).isEqualTo(usd("79.98"));
        assertThat(day2.refundRevenue()).isEqualTo(usd("12.61"));
        assertThat(day2.refundTax()).isEqualTo(usd("1.03"));
        assertThat(day2.refundPaid()).isEqualTo(usd("13.64"));
        assertThat(day2.netRevenue()).isEqualTo(usd("67.37"));
        assertThat(day2.deferredOpening()).isEqualTo(usd("89.98"));
        assertThat(day2.deferredClosing()).isEqualTo(usd("10.00"));
        assertThat(r.checks()).allMatch(CrossCheck::matched);
    }

    @Test
    void dailyRevenueRefundBeforeRecognitionAndCompensationCoupon() {
        List<PostingLine> ps = List.of(
                p(T1, "PAY", "BUYER_RECEIPT_SUSPENSE", "D", "15.00"),
                p(T1, "PAY", "COMPENSATION_COUPON_LIABILITY", "D", "5.00"),
                p(T1, "PAY", "DEFERRED_REVENUE", "C", "20.00"),
                p(T1, "ADJUSTMENT", "DEFERRED_REVENUE", "D", "2.00"),
                p(T1, "ADJUSTMENT", "REFUND_SUSPENSE", "C", "2.00"),
                p(T1, "FEE", "CHANNEL_FEE", "D", "0.74"));
        DailyRevenueReport r = FinanceReports.dailyRevenue(
                D1,
                D1,
                List.of(new OrderTotals(
                        T1, d("15.00"), d("20.00"), d("5.00"), d("0"), d("0"), d("0"), d("0"), d("-5.00"))),
                ps,
                List.of(),
                null);
        DailyRevenueRow row = r.rows().get(0);
        assertThat(row.refundDeferred()).isEqualTo(usd("2.00"));
        assertThat(row.discounts()).isEqualTo(usd("5.00"));
        assertThat(row.deferredClosing()).isEqualTo(usd("18.00"));
        assertThat(r.checks().get(1).matched()).isTrue();
    }

    @Test
    void ledgerBalancesAreBalanced() {
        LedgerBalanceReport r = FinanceReports.ledgerBalances(
                D1,
                D2,
                List.of(
                        new AccountTotal("DEFERRED_REVENUE", d("0"), d("10.00")),
                        new AccountTotal("PLATFORM_BANK", d("10.00"), d("0"))),
                postings());
        assertThat(r.balanced()).isTrue();
        assertThat(r.totalDebit()).isEqualTo(r.totalCredit());
        assertThat(r.rows()).extracting(x -> x.accountCode()).contains("DEFERRED_REVENUE", "PLATFORM_CLEARING:STRIPE");
        var deferred = r.rows().stream()
                .filter(x -> x.accountCode().equals("DEFERRED_REVENUE"))
                .findFirst()
                .orElseThrow();
        assertThat(deferred.accountName()).isEqualTo("合同负债");
        assertThat(deferred.opening()).isEqualTo(usd("-10.00"));
        assertThat(deferred.debit()).isEqualTo(usd("79.98"));
        assertThat(deferred.credit()).isEqualTo(usd("79.98"));
        assertThat(deferred.closing()).isEqualTo(usd("-10.00"));
        var clearing = r.rows().stream()
                .filter(x -> x.accountCode().equals("PLATFORM_CLEARING:STRIPE"))
                .findFirst()
                .orElseThrow();
        assertThat(clearing.accountName()).isEqualTo("平台渠道待清算资金");
        assertThat(clearing.closing()).isEqualTo(usd("73.09"));
    }

    @Test
    void unbalancedLedgerIsFlagged() {
        List<PostingLine> ps = postings();
        ps.remove(0);
        LedgerBalanceReport r = FinanceReports.ledgerBalances(D1, D2, List.of(), ps);
        assertThat(r.balanced()).isFalse();
        assertThat(r.closingTotal()).isEqualTo(usd("-86.73"));
    }

    @Test
    void accountNamesAndBusinessDay() {
        assertThat(LedgerAccounts.name("SELLER_PENDING:1024")).isEqualTo("商家待结算");
        assertThat(LedgerAccounts.name("UNKNOWN")).isEmpty();
        assertThat(LedgerAccounts.name(null)).isEmpty();
        assertThat(BusinessDay.of(Instant.parse("2026-12-11T07:59:59Z"))).isEqualTo(D1);
        assertThat(BusinessDay.end(D1)).isEqualTo(Instant.parse("2026-12-11T08:00:00Z"));
        assertThat(BusinessDay.previous(java.time.Clock.fixed(T2, java.time.ZoneOffset.UTC)))
                .isEqualTo(D1);
    }

    @Test
    void csvEscapesAndHashes() {
        Csv csv = new Csv()
                .header("a", "b")
                .row("x,y", "=cmd")
                .row("-1.50", "say \"hi\"")
                .row(null, "-x");
        assertThat(csv.rows()).isEqualTo(3);
        assertThat(csv.content()).isEqualTo("a,b\r\n\"x,y\",'=cmd\r\n-1.50,\"say \"\"hi\"\"\"\r\n,'-x\r\n");
        assertThat(Csv.sha256("abc")).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    /** 按支付方式拆分（迭代 5 切片 5E）：按业务日 × 渠道 × 方式汇总，手续费退回为负、拒付返还抵扣，提现不计入，期间合计。 */
    @Test
    void paymentMethodsSplitByDayProviderAndMethod() {
        List<FinanceRows.PayFlowTotal> flows = List.of(
                new FinanceRows.PayFlowTotal(T1, "stripe", "CARD", "COLLECT", 1, 2, new BigDecimal("200.00")),
                new FinanceRows.PayFlowTotal(T1, "stripe", "CARD", "FEE", -1, 2, new BigDecimal("6.40")),
                new FinanceRows.PayFlowTotal(T1, "paypal", "PAYPAL", "COLLECT", 1, 1, new BigDecimal("100.00")),
                new FinanceRows.PayFlowTotal(T1, "paypal", "PAYPAL", "FEE", -1, 1, new BigDecimal("3.98")),
                new FinanceRows.PayFlowTotal(T2, "paypal", "PAYPAL", "REFUND", -1, 1, new BigDecimal("30.00")),
                new FinanceRows.PayFlowTotal(T2, "paypal", "PAYPAL", "FEE", 1, 1, new BigDecimal("0.50")),
                new FinanceRows.PayFlowTotal(T2, "paypal", "PAYPAL", "DISPUTE", -1, 1, new BigDecimal("70.00")),
                new FinanceRows.PayFlowTotal(T2, "paypal", "PAYPAL", "DISPUTE_REVERSAL", 1, 1, new BigDecimal("70.00")),
                new FinanceRows.PayFlowTotal(T2, "paypal", "UNKNOWN", "PAYOUT", -1, 1, new BigDecimal("50.00")));
        var r = FinanceReports.paymentMethods(D1, D2, flows);
        assertThat(r.rows()).hasSize(3);
        assertThat(r.rows().getFirst().businessDay()).isEqualTo(D1);
        assertThat(r.totals()).hasSize(2);
        var pp = r.totals().stream()
                .filter(x -> "paypal".equals(x.provider()))
                .findFirst()
                .orElseThrow();
        assertThat(pp.payments()).isEqualTo(1);
        assertThat(pp.collected()).isEqualTo(Money.usd("100.00"));
        assertThat(pp.refunded()).isEqualTo(Money.usd("30.00"));
        assertThat(pp.fees()).isEqualTo(Money.usd("3.48"));
        assertThat(pp.disputes()).isEqualTo(Money.usd("0.00"));
        assertThat(pp.net()).isEqualTo(Money.usd("66.52"));
        var card = r.totals().stream()
                .filter(x -> "CARD".equals(x.method()))
                .findFirst()
                .orElseThrow();
        assertThat(card.net()).isEqualTo(Money.usd("193.60"));
    }

    /** 取数已在 SQL 按业务日聚合（变更 iteration-5 #858）：日汇总行的子单数与补算条数按 count 计入，结果与逐行相同。 */
    @Test
    void dayAggregatedRowsCountOrdersAndPendingRecalcs() {
        Instant day1 = com.yuanyuan.report.domain.BusinessDay.start(D1);
        DailyRevenueReport r = FinanceReports.dailyRevenue(
                D1,
                D1,
                List.of(new OrderTotals(
                        day1, d("173.46"), d("149.96"), d("0"), d("10.00"), d("0"), d("12.94"), d("0.56"), d("0"), 2)),
                List.of(),
                List.of(),
                BigDecimal.ZERO);
        assertThat(r.rows().getFirst().paidOrders()).isEqualTo(2);
        assertThat(r.rows().getFirst().orderPayAmount()).isEqualTo(usd("173.46"));

        SalesTaxReport t = FinanceReports.salesTaxFromTotals(
                D1,
                D1,
                Granularity.DAY,
                List.of(),
                List.of(new TaxRefundLine("CA", day1, d("1.03"), d("0"), d("12.61"))),
                List.of(
                        new RecalcLine("CA", day1, "PENDING", d("0"), 3),
                        new RecalcLine("CA", day1, "DONE", d("0.42"), 2)),
                List.of());
        SalesTaxRow ca = t.rows().getFirst();
        assertThat(ca.period()).isEqualTo(D1.toString());
        assertThat(ca.recalcPending()).isEqualTo(3);
        assertThat(ca.recalcDifference()).isEqualTo(usd("0.42"));
        assertThat(ca.taxRefunded()).isEqualTo(usd("1.03"));
    }
}
