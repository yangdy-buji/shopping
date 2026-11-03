package com.yuanyuan.web.admin.report;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.report.api.FinanceReportApi;
import com.yuanyuan.report.api.FinanceReportApi.CsvFile;
import com.yuanyuan.report.api.FinanceReportApi.Granularity;
import com.yuanyuan.report.api.FinanceReportApi.ReportType;
import com.yuanyuan.report.api.ReconciliationApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 资金与结算 · 财务报表与每日对账（管理后台 #20；通知与统计 §7.1；迭代 4 切片 1，变更 iteration-4 #21、#25）。
 * 权限 settlement:read（与账本查询相同，财务角色持有）；查询只读不写审计，CSV 下载记审计 report:finance:export（与审计同一事务）。
 * 日期参数为业务日（America/Los_Angeles，yyyy-MM-dd）。
 */
@Tag(name = "admin-report")
@RestController
@RequestMapping("/api/admin/v1/reports")
@RequirePermission(Permissions.SETTLEMENT_READ)
class ReportAdminController {

    private final FinanceReportApi finance;
    private final ReconciliationApi reconciliation;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ReportAdminController(
            FinanceReportApi finance, ReconciliationApi reconciliation, AuditApi audit, TransactionTemplate tx) {
        this.finance = finance;
        this.reconciliation = reconciliation;
        this.audit = audit;
        this.tx = tx;
    }

    /** 按支付方式拆分的一行（迭代 5 切片 5E）；businessDay 为空表示期间合计。 */
    record ReportPaymentMethodRow(
            LocalDate businessDay,
            String provider,
            String method,
            int payments,
            ReportMoney collected,
            ReportMoney refunded,
            ReportMoney fees,
            ReportMoney disputes,
            ReportMoney net) {
        static ReportPaymentMethodRow of(FinanceReportApi.PaymentMethodRow x) {
            return new ReportPaymentMethodRow(
                    x.businessDay(),
                    x.provider(),
                    x.method(),
                    x.payments(),
                    ReportMoney.of(x.collected()),
                    ReportMoney.of(x.refunded()),
                    ReportMoney.of(x.fees()),
                    ReportMoney.of(x.disputes()),
                    ReportMoney.of(x.net()));
        }
    }

    record ReportPaymentMethods(
            LocalDate from, LocalDate to, List<ReportPaymentMethodRow> rows, List<ReportPaymentMethodRow> totals) {}

    record ReportMoney(String amount, String currency) {
        static ReportMoney of(Money m) {
            return m == null
                    ? null
                    : new ReportMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record ReportCrossCheck(
            String item, ReportMoney orderSide, ReportMoney ledgerSide, ReportMoney difference, boolean matched) {
        static List<ReportCrossCheck> of(List<FinanceReportApi.CrossCheck> checks) {
            return checks.stream()
                    .map(c -> new ReportCrossCheck(
                            c.item(),
                            ReportMoney.of(c.orderSide()),
                            ReportMoney.of(c.ledgerSide()),
                            ReportMoney.of(c.difference()),
                            c.matched()))
                    .toList();
        }
    }

    record ReportSalesTaxRow(
            String period,
            String state,
            int orders,
            ReportMoney taxableSales,
            ReportMoney exemptSales,
            ReportMoney taxCollected,
            ReportMoney regulatoryFee,
            ReportMoney taxRefunded,
            ReportMoney regulatoryFeeRefunded,
            ReportMoney netTax,
            int estimatedOrders,
            int recalcPending,
            ReportMoney recalcDifference) {}

    record ReportSalesTax(
            LocalDate from,
            LocalDate to,
            String granularity,
            List<ReportSalesTaxRow> rows,
            List<ReportCrossCheck> checks) {}

    record ReportDailyRevenueRow(
            LocalDate businessDay,
            int paidOrders,
            ReportMoney itemSales,
            ReportMoney discounts,
            ReportMoney freight,
            ReportMoney taxCollected,
            ReportMoney orderPayAmount,
            ReportMoney deferredBooked,
            ReportMoney revenueRecognized,
            ReportMoney refundDeferred,
            ReportMoney refundRevenue,
            ReportMoney refundTax,
            ReportMoney refundPaid,
            ReportMoney netRevenue,
            ReportMoney deferredOpening,
            ReportMoney deferredClosing) {}

    record ReportDailyRevenue(
            LocalDate from, LocalDate to, List<ReportDailyRevenueRow> rows, List<ReportCrossCheck> checks) {}

    record ReportLedgerRow(
            String accountCode,
            String accountName,
            ReportMoney opening,
            ReportMoney debit,
            ReportMoney credit,
            ReportMoney closing) {}

    record ReportLedgerBalance(
            LocalDate from,
            LocalDate to,
            List<ReportLedgerRow> rows,
            ReportMoney totalDebit,
            ReportMoney totalCredit,
            ReportMoney closingTotal,
            boolean balanced) {}

    record ReportDaySummary(
            LocalDate businessDay,
            int consistencyDiffs,
            int amountDiffs,
            int taxRecalcDiffs,
            int eventsIncomplete,
            int totalDiffs,
            boolean zeroDiff,
            Instant computedAt) {
        static ReportDaySummary of(ReconciliationApi.DaySummary s) {
            return new ReportDaySummary(
                    s.businessDay(),
                    s.consistencyDiffs(),
                    s.amountDiffs(),
                    s.taxRecalcDiffs(),
                    s.eventsIncomplete(),
                    s.totalDiffs(),
                    s.zeroDiff(),
                    s.computedAt());
        }
    }

    record ReportConsistencyDiff(int checkNo, String orderNo, String status, String snapshot, Instant createdAt) {}

    record ReportAmountDiff(
            String checkCode,
            String parentOrderNo,
            String refNo,
            ReportMoney expected,
            ReportMoney actual,
            ReportMoney difference,
            String status,
            Instant createdAt) {}

    record ReportTaxRecalcDiff(
            String orderNo,
            String shipToState,
            String status,
            ReportMoney estimated,
            ReportMoney recalculated,
            ReportMoney difference) {}

    record ReportReconciliation(
            LocalDate businessDay,
            boolean snapshot,
            ReportDaySummary summary,
            int zeroDiffStreak,
            LocalDate streakSince,
            List<ReportConsistencyDiff> consistencyDiffs,
            List<ReportAmountDiff> amountDiffs,
            List<ReportTaxRecalcDiff> taxRecalcDiffs,
            List<ReportDaySummary> recent) {}

    @Operation(summary = "按州销售税（州 × 月或日；granularity = MONTH / DAY，默认 MONTH）")
    @GetMapping("/finance/sales-tax")
    ReportSalesTax salesTax(
            @RequestParam String from, @RequestParam String to, @RequestParam(required = false) String granularity) {
        FinanceReportApi.SalesTaxReport r = finance.salesTaxByState(date(from), date(to), granularity(granularity));
        return new ReportSalesTax(
                r.from(),
                r.to(),
                r.granularity().name(),
                r.rows().stream()
                        .map(x -> new ReportSalesTaxRow(
                                x.period(),
                                x.state(),
                                x.orders(),
                                ReportMoney.of(x.taxableSales()),
                                ReportMoney.of(x.exemptSales()),
                                ReportMoney.of(x.taxCollected()),
                                ReportMoney.of(x.regulatoryFee()),
                                ReportMoney.of(x.taxRefunded()),
                                ReportMoney.of(x.regulatoryFeeRefunded()),
                                ReportMoney.of(x.netTax()),
                                x.estimatedOrders(),
                                x.recalcPending(),
                                ReportMoney.of(x.recalcDifference())))
                        .toList(),
                ReportCrossCheck.of(r.checks()));
    }

    @Operation(summary = "按日收入与退款（每个业务日一行；账本为准，订单侧交叉核对）")
    @GetMapping("/finance/daily-revenue")
    ReportDailyRevenue dailyRevenue(@RequestParam String from, @RequestParam String to) {
        FinanceReportApi.DailyRevenueReport r = finance.dailyRevenue(date(from), date(to));
        return new ReportDailyRevenue(
                r.from(),
                r.to(),
                r.rows().stream()
                        .map(x -> new ReportDailyRevenueRow(
                                x.businessDay(),
                                x.paidOrders(),
                                ReportMoney.of(x.itemSales()),
                                ReportMoney.of(x.discounts()),
                                ReportMoney.of(x.freight()),
                                ReportMoney.of(x.taxCollected()),
                                ReportMoney.of(x.orderPayAmount()),
                                ReportMoney.of(x.deferredBooked()),
                                ReportMoney.of(x.revenueRecognized()),
                                ReportMoney.of(x.refundDeferred()),
                                ReportMoney.of(x.refundRevenue()),
                                ReportMoney.of(x.refundTax()),
                                ReportMoney.of(x.refundPaid()),
                                ReportMoney.of(x.netRevenue()),
                                ReportMoney.of(x.deferredOpening()),
                                ReportMoney.of(x.deferredClosing())))
                        .toList(),
                ReportCrossCheck.of(r.checks()));
    }

    @Operation(operationId = "financePaymentMethods", summary = "按支付方式拆分（每个业务日 × 渠道 × 支付方式：收款、退款、手续费、拒付净扣回、净额；另给期间合计）")
    @GetMapping("/finance/payment-methods")
    ReportPaymentMethods paymentMethods(@RequestParam String from, @RequestParam String to) {
        FinanceReportApi.PaymentMethodReport r = finance.paymentMethods(date(from), date(to));
        return new ReportPaymentMethods(
                r.from(),
                r.to(),
                r.rows().stream().map(ReportPaymentMethodRow::of).toList(),
                r.totals().stream().map(ReportPaymentMethodRow::of).toList());
    }

    @Operation(summary = "账本科目余额（期初、本期借贷、期末；balanced = false 表示借贷不平，CSV 导出会失败）")
    @GetMapping("/finance/ledger-balances")
    ReportLedgerBalance ledgerBalances(@RequestParam String from, @RequestParam String to) {
        FinanceReportApi.LedgerBalanceReport r = finance.ledgerBalances(date(from), date(to));
        return new ReportLedgerBalance(
                r.from(),
                r.to(),
                r.rows().stream()
                        .map(x -> new ReportLedgerRow(
                                x.accountCode(),
                                x.accountName(),
                                ReportMoney.of(x.opening()),
                                ReportMoney.of(x.debit()),
                                ReportMoney.of(x.credit()),
                                ReportMoney.of(x.closing())))
                        .toList(),
                ReportMoney.of(r.totalDebit()),
                ReportMoney.of(r.totalCredit()),
                ReportMoney.of(r.closingTotal()),
                r.balanced());
    }

    @Operation(
            summary =
                    "导出 CSV（type：sales-tax / daily-revenue / ledger-balances / payment-methods；记审计 report:finance:export；"
                            + "响应头 X-Content-SHA256 为文件摘要）")
    @GetMapping("/finance/{type}.csv")
    ResponseEntity<byte[]> export(
            @PathVariable String type,
            @RequestParam String from,
            @RequestParam String to,
            @RequestParam(required = false) String granularity,
            HttpServletRequest http) {
        ReportType reportType = switch (type) {
            case "sales-tax" -> ReportType.SALES_TAX_BY_STATE;
            case "daily-revenue" -> ReportType.DAILY_REVENUE_REFUND;
            case "ledger-balances" -> ReportType.LEDGER_BALANCE;
            case "payment-methods" -> ReportType.PAYMENT_METHOD;
            default -> throw new BizException(CommonError.COMMON_NOT_FOUND);
        };
        LocalDate f = date(from);
        LocalDate t = date(to);
        CsvFile file = finance.exportCsv(reportType, f, t, granularity(granularity));
        long operator = Auth.admin(http).accountId();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("from", f.toString());
        detail.put("to", t.toString());
        detail.put("rows", file.rowCount());
        detail.put("sha256", file.sha256());
        tx.executeWithoutResult(status -> audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                "report:finance:export",
                "REPORT",
                reportType.name(),
                detail,
                null,
                http.getRemoteAddr())));
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.filename() + "\"")
                .header("X-Content-SHA256", file.sha256())
                .body(file.content().getBytes(StandardCharsets.UTF_8));
    }

    @Operation(summary = "每日对账差异汇总（businessDay 缺省为前一业务日）：巡检差异、金额差异、税务补算差异、事件未完成数与连续零差异天数")
    @GetMapping("/reconciliation")
    ReportReconciliation reconciliation(@RequestParam(required = false) String businessDay) {
        ReconciliationApi.ReconciliationView v =
                reconciliation.daily(businessDay == null || businessDay.isBlank() ? null : date(businessDay));
        return new ReportReconciliation(
                v.businessDay(),
                v.snapshot(),
                ReportDaySummary.of(v.summary()),
                v.zeroDiffStreak(),
                v.streakSince(),
                v.consistencyDiffs().stream()
                        .map(c -> new ReportConsistencyDiff(
                                c.checkNo(), c.orderNo(), c.status(), c.snapshot(), c.createdAt()))
                        .toList(),
                v.amountDiffs().stream()
                        .map(a -> new ReportAmountDiff(
                                a.checkCode(),
                                a.parentOrderNo(),
                                a.refNo(),
                                ReportMoney.of(a.expected()),
                                ReportMoney.of(a.actual()),
                                ReportMoney.of(a.difference()),
                                a.status(),
                                a.createdAt()))
                        .toList(),
                v.taxRecalcDiffs().stream()
                        .map(x -> new ReportTaxRecalcDiff(
                                x.orderNo(),
                                x.shipToState(),
                                x.status(),
                                ReportMoney.of(x.estimated()),
                                ReportMoney.of(x.recalculated()),
                                ReportMoney.of(x.difference())))
                        .toList(),
                v.recent().stream().map(ReportDaySummary::of).toList());
    }

    static LocalDate date(String s) {
        try {
            return LocalDate.parse(s.trim());
        } catch (DateTimeParseException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.dateMustBeYyyyMM"));
        }
    }

    static Granularity granularity(String s) {
        if (s == null || s.isBlank()) {
            return Granularity.MONTH;
        }
        try {
            return Granularity.valueOf(s.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.granularityMustBeMONTHOr"));
        }
    }
}
