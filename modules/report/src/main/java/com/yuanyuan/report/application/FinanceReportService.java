package com.yuanyuan.report.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.report.api.FinanceReportApi;
import com.yuanyuan.report.api.ReportError;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.domain.Csv;
import com.yuanyuan.report.domain.FinanceReports;
import com.yuanyuan.report.domain.FinanceRows.AccountTotal;
import com.yuanyuan.report.infrastructure.readonly.CrossModuleQueries;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 财务报表（通知与统计 §7.1；变更 iteration-4 #21）：取数经只读数据源，口径见 {@link FinanceReports}。 */
@Service
class FinanceReportService implements FinanceReportApi {

    private static final Logger log = LoggerFactory.getLogger(FinanceReportService.class);

    private final CrossModuleQueries queries;

    FinanceReportService(CrossModuleQueries queries) {
        this.queries = queries;
    }

    @Override
    public SalesTaxReport salesTaxByState(LocalDate from, LocalDate to, Granularity granularity) {
        validate(from, to);
        Instant f = BusinessDay.start(from);
        Instant t = BusinessDay.end(to);
        return FinanceReports.salesTaxFromTotals(
                from,
                to,
                granularity == null ? Granularity.MONTH : granularity,
                queries.taxDayTotals(f, t),
                queries.taxRefunds(f, t),
                queries.recalcs(f, t),
                queries.postings(f, t));
    }

    @Override
    public DailyRevenueReport dailyRevenue(LocalDate from, LocalDate to) {
        validate(from, to);
        Instant f = BusinessDay.start(from);
        Instant t = BusinessDay.end(to);
        BigDecimal deferredOpening = BigDecimal.ZERO;
        for (AccountTotal a : queries.totalsBefore(f)) {
            if (FinanceReports.DEFERRED_REVENUE.equals(a.accountCode())) {
                deferredOpening = a.credit().subtract(a.debit());
            }
        }
        return FinanceReports.dailyRevenue(
                from,
                to,
                queries.orderTotals(f, t),
                queries.postings(f, t),
                queries.refundsPaid(f, t),
                deferredOpening);
    }

    @Override
    public PaymentMethodReport paymentMethods(LocalDate from, LocalDate to) {
        validate(from, to);
        return FinanceReports.paymentMethods(
                from, to, queries.payFlowTotals(BusinessDay.start(from), BusinessDay.end(to)));
    }

    @Override
    public LedgerBalanceReport ledgerBalances(LocalDate from, LocalDate to) {
        validate(from, to);
        Instant f = BusinessDay.start(from);
        LedgerBalanceReport r = FinanceReports.ledgerBalances(
                from, to, queries.totalsBefore(f), queries.postings(f, BusinessDay.end(to)));
        if (!r.balanced()) {
            log.error(
                    "ledger out of balance for {}..{}: debit={} credit={} closing={}",
                    from,
                    to,
                    r.totalDebit().toPlainString(),
                    r.totalCredit().toPlainString(),
                    r.closingTotal().toPlainString());
        }
        return r;
    }

    @Override
    public CsvFile exportCsv(ReportType type, LocalDate from, LocalDate to, Granularity granularity) {
        Csv csv = new Csv();
        String name;
        switch (type) {
            case SALES_TAX_BY_STATE -> {
                SalesTaxReport r = salesTaxByState(from, to, granularity);
                csv.header(
                        "period",
                        "state",
                        "orders",
                        "taxable_sales",
                        "exempt_sales",
                        "tax_collected",
                        "regulatory_fee",
                        "tax_refunded",
                        "regulatory_fee_refunded",
                        "net_tax",
                        "estimated_orders",
                        "recalc_pending",
                        "recalc_difference",
                        "currency");
                for (SalesTaxRow x : r.rows()) {
                    csv.row(
                            x.period(),
                            x.state(),
                            x.orders(),
                            a(x.taxableSales()),
                            a(x.exemptSales()),
                            a(x.taxCollected()),
                            a(x.regulatoryFee()),
                            a(x.taxRefunded()),
                            a(x.regulatoryFeeRefunded()),
                            a(x.netTax()),
                            x.estimatedOrders(),
                            x.recalcPending(),
                            a(x.recalcDifference()),
                            SiteContext.currencyCode());
                }
                name = "sales-tax-by-state";
            }
            case DAILY_REVENUE_REFUND -> {
                DailyRevenueReport r = dailyRevenue(from, to);
                csv.header(
                        "business_day",
                        "paid_orders",
                        "item_sales",
                        "discounts",
                        "freight",
                        "tax_collected",
                        "order_pay_amount",
                        "deferred_booked",
                        "revenue_recognized",
                        "refund_deferred",
                        "refund_revenue",
                        "refund_tax",
                        "refund_paid",
                        "net_revenue",
                        "deferred_opening",
                        "deferred_closing",
                        "currency");
                for (DailyRevenueRow x : r.rows()) {
                    csv.row(
                            x.businessDay(),
                            x.paidOrders(),
                            a(x.itemSales()),
                            a(x.discounts()),
                            a(x.freight()),
                            a(x.taxCollected()),
                            a(x.orderPayAmount()),
                            a(x.deferredBooked()),
                            a(x.revenueRecognized()),
                            a(x.refundDeferred()),
                            a(x.refundRevenue()),
                            a(x.refundTax()),
                            a(x.refundPaid()),
                            a(x.netRevenue()),
                            a(x.deferredOpening()),
                            a(x.deferredClosing()),
                            SiteContext.currencyCode());
                }
                name = "daily-revenue-refund";
            }
            case LEDGER_BALANCE -> {
                LedgerBalanceReport r = ledgerBalances(from, to);
                if (!r.balanced()) {
                    throw new BizException(ReportError.REPORT_LEDGER_UNBALANCED);
                }
                csv.header("account_code", "account_name", "opening", "debit", "credit", "closing", "currency");
                for (LedgerBalanceRow x : r.rows()) {
                    csv.row(
                            x.accountCode(),
                            x.accountName(),
                            a(x.opening()),
                            a(x.debit()),
                            a(x.credit()),
                            a(x.closing()),
                            SiteContext.currencyCode());
                }
                csv.row(
                        "TOTAL",
                        "",
                        "",
                        a(r.totalDebit()),
                        a(r.totalCredit()),
                        a(r.closingTotal()),
                        SiteContext.currencyCode());
                name = "ledger-balance";
            }
            case PAYMENT_METHOD -> {
                PaymentMethodReport r = paymentMethods(from, to);
                csv.header(
                        "business_day",
                        "provider",
                        "method",
                        "payments",
                        "collected",
                        "refunded",
                        "fees",
                        "disputes",
                        "net",
                        "currency");
                for (PaymentMethodRow x : r.rows()) {
                    csv.row(
                            x.businessDay(),
                            x.provider(),
                            x.method(),
                            x.payments(),
                            a(x.collected()),
                            a(x.refunded()),
                            a(x.fees()),
                            a(x.disputes()),
                            a(x.net()),
                            SiteContext.currencyCode());
                }
                for (PaymentMethodRow x : r.totals()) {
                    csv.row(
                            "TOTAL",
                            x.provider(),
                            x.method(),
                            x.payments(),
                            a(x.collected()),
                            a(x.refunded()),
                            a(x.fees()),
                            a(x.disputes()),
                            a(x.net()),
                            SiteContext.currencyCode());
                }
                name = "payment-methods";
            }
            default -> throw new IllegalArgumentException(type.name());
        }
        String content = csv.content();
        String filename = String.format(Locale.ROOT, "%s_%s_%s.csv", name, from, to);
        return new CsvFile(filename, content, csv.rows(), Csv.sha256(content));
    }

    static void validate(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to) || ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new BizException(ReportError.REPORT_INVALID_PERIOD);
        }
    }

    private static String a(Money m) {
        return m == null ? "" : m.toPlainString();
    }
}
