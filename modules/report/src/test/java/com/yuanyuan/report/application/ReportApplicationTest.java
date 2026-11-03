package com.yuanyuan.report.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.report.api.FinanceReportApi.CsvFile;
import com.yuanyuan.report.api.FinanceReportApi.Granularity;
import com.yuanyuan.report.api.FinanceReportApi.ReportType;
import com.yuanyuan.report.api.ReconciliationApi.ReconciliationView;
import com.yuanyuan.report.api.ReportError;
import com.yuanyuan.report.domain.AmountRules;
import com.yuanyuan.report.domain.ConsistencyRules;
import com.yuanyuan.report.domain.FinanceReports;
import com.yuanyuan.report.domain.FinanceRows.AccountTotal;
import com.yuanyuan.report.domain.FinanceRows.OrderTotals;
import com.yuanyuan.report.domain.FinanceRows.PostingLine;
import com.yuanyuan.report.domain.FinanceRows.TaxLine;
import com.yuanyuan.report.infrastructure.ReportMapper;
import com.yuanyuan.report.infrastructure.ReportMapper.AmountDiffRow;
import com.yuanyuan.report.infrastructure.ReportMapper.ConsistencyDiffRow;
import com.yuanyuan.report.infrastructure.ReportMapper.SummaryRow;
import com.yuanyuan.report.infrastructure.readonly.CrossModuleQueries;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** 报表应用服务：巡检写差异与指标、对账汇总与连续零差异天数、财务报表期间校验与 CSV、每日任务取前一业务日。 */
class ReportApplicationTest {

    /** 洛杉矶 12-11 05:00 → 前一业务日 12-10。 */
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-11T13:00:00Z"), ZoneOffset.UTC);

    static final LocalDate DAY = LocalDate.of(2026, 12, 10);

    final CrossModuleQueries queries = mock(CrossModuleQueries.class);
    final ReportMapper mapper = mock(ReportMapper.class);
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final AtomicLong seq = new AtomicLong();
    final IdGenerator ids = seq::incrementAndGet;

    ObjectProvider<MeterRegistry> meters() {
        StaticListableBeanFactory f = new StaticListableBeanFactory();
        f.addBean("registry", registry);
        return f.getBeanProvider(MeterRegistry.class);
    }

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static ConsistencyRules.Facts closedButNotRefunded() {
        return new ConsistencyRules.Facts(
                "CLOSED",
                "PAID",
                DeliveryBy.PLATFORM,
                d("50.00"),
                d("0"),
                "NONE",
                d("0"),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                false,
                0,
                false,
                false,
                List.of(),
                new ConsistencyRules.CrossFacts(
                        List.of(new ConsistencyRules.LineFact(1, d("1"), d("1"), d("0"))),
                        List.of(new ConsistencyRules.AftersaleFact("AS1", "REFUND_ONLY_UNSHIPPED", "REFUNDED", null)),
                        List.of(),
                        new ConsistencyRules.PaymentFact(d("50.00"), d("0"), d("0"), d("0"), false)));
    }

    /** 候选按子单号游标翻页（变更 iteration-4 #195）：满页继续取下一页，游标为上一页最后一个子单号。 */
    @Test
    void consistencyCandidatesArePagedByOrderNoCursor() {
        SysConfig config = key -> Optional.empty();
        List<String> first = new ArrayList<>();
        for (int i = 0; i < CrossModuleQueries.CANDIDATE_PAGE; i++) {
            first.add("S%05d".formatted(i));
        }
        when(queries.consistencyCandidates(any(), any(), eq(""), eq(CrossModuleQueries.CANDIDATE_PAGE)))
                .thenReturn(first);
        when(queries.consistencyCandidates(any(), any(), eq(first.getLast()), eq(CrossModuleQueries.CANDIDATE_PAGE)))
                .thenReturn(List.of("S99999"));
        when(queries.consistencyFacts(anyString())).thenReturn(Optional.empty());
        new ConsistencyCheckService(queries, mapper, config, ids, meters(), CLOCK).run(DAY);
        verify(queries, times(CrossModuleQueries.CANDIDATE_PAGE + 1)).consistencyFacts(anyString());
        verify(queries).consistencyFacts("S99999");
        verify(queries, times(2)).consistencyCandidates(any(), any(), anyString(), anyInt());
    }

    @Test
    void consistencyCheckRecordsHitsAndMetrics() {
        SysConfig config = key -> Optional.empty();
        when(queries.consistencyCandidates(any(), any(), eq(""), anyInt())).thenReturn(List.of("S1", "S2", "S3"));
        when(queries.consistencyFacts("S1")).thenReturn(Optional.of(closedButNotRefunded()));
        when(queries.consistencyFacts("S2")).thenReturn(Optional.empty());
        when(queries.consistencyFacts("S3")).thenThrow(new IllegalStateException("boom"));
        when(mapper.insertConsistency(anyLong(), any(), anyInt(), anyString(), anyString(), any()))
                .thenReturn(1);
        when(mapper.consistencyOpenCounts()).thenReturn(List.of(Map.of("CHECKNO", 4, "N", 2L)));
        ConsistencyCheckService service = new ConsistencyCheckService(queries, mapper, config, ids, meters(), CLOCK);
        Map<Integer, Integer> hits = service.run(DAY);
        assertThat(hits).containsOnlyKeys(4, 10);
        verify(mapper)
                .insertConsistency(
                        anyLong(), eq(DAY), eq(10), eq("S1"), org.mockito.ArgumentMatchers.contains("AS1"), any());
        assertThat(registry.get("report.consistency.violations")
                        .tag("check", "4")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        assertThat(registry.get("report.consistency.open")
                        .tag("check", "4")
                        .gauge()
                        .value())
                .isEqualTo(2.0);
        Map<String, Object> snapshot = ConsistencyCheckService.snapshot(closedButNotRefunded());
        assertThat(snapshot).containsKeys("aftersales", "lines", "payment");
    }

    @Test
    void amountCheckWritesDifferences() {
        when(queries.paymentFacts(any(), any()))
                .thenReturn(List.of(new AmountRules.PaymentFacts(
                        "P1",
                        d("10.00"),
                        "PAID",
                        d("10.00"),
                        d("10.00"),
                        d("10.00"),
                        d("10.00"),
                        d("9.00"),
                        d("10.00"))));
        when(queries.refundFacts(any(), any()))
                .thenReturn(List.of(new AmountRules.RefundFacts(
                        "P1",
                        "R1",
                        "AFTERSALE",
                        "ONLINE",
                        d("5.00"),
                        d("5.00"),
                        d("0"),
                        d("5.00"),
                        d("5.00"),
                        null,
                        false)));
        when(queries.suspenseBalance(any())).thenReturn(d("1.00"));
        when(mapper.insertAmount(anyLong(), any(), anyString(), anyString(), anyString(), any(), any(), any(), any()))
                .thenReturn(1, 0);
        when(mapper.amountOpenCount()).thenReturn(2L);
        AmountCheckService service = new AmountCheckService(queries, mapper, ids, meters(), CLOCK);
        List<AmountRules.Diff> diffs = service.run(DAY);
        assertThat(diffs)
                .extracting(AmountRules.Diff::checkCode)
                .containsExactly(AmountRules.LEDGER_RECEIPT, AmountRules.LEDGER_SUSPENSE);
        assertThat(registry.get("report.amount-check.open").gauge().value()).isEqualTo(2.0);
        service.run(DAY);
        assertThat(registry.get("report.amount-check.diffs")
                        .tag("check", AmountRules.LEDGER_RECEIPT)
                        .counter()
                        .count())
                .isEqualTo(2.0);
    }

    static SummaryRow summary(LocalDate day, int total) {
        SummaryRow r = new SummaryRow();
        r.businessDay = day;
        r.amountDiffs = total;
        r.totalDiffs = total;
        r.zeroDiff = total == 0;
        r.computedAt = LocalDateTime.of(2026, 12, 11, 12, 0);
        return r;
    }

    @Test
    void streakCountsConsecutiveZeroDays() {
        ReconciliationService service = new ReconciliationService(queries, mapper, meters(), CLOCK);
        when(mapper.summariesUpTo(eq(DAY), anyInt()))
                .thenReturn(List.of(
                        summary(DAY, 0),
                        summary(DAY.minusDays(1), 0),
                        summary(DAY.minusDays(2), 0),
                        summary(DAY.minusDays(4), 0)));
        assertThat(service.streak(DAY)).containsExactly(3, 0);
        when(mapper.summariesUpTo(eq(DAY.plusDays(2)), anyInt()))
                .thenReturn(List.of(summary(DAY, 0), summary(DAY.minusDays(1), 3)));
        assertThat(service.streak(DAY.plusDays(2))).containsExactly(1, 2);
        when(mapper.summariesUpTo(eq(DAY.minusDays(10)), anyInt())).thenReturn(List.of());
        assertThat(service.streak(DAY.minusDays(10))).containsExactly(0, 0);
    }

    @Test
    void snapshotSavesSummaryAndGauges() {
        ReconciliationService service = new ReconciliationService(queries, mapper, meters(), CLOCK);
        when(mapper.countConsistency(DAY)).thenReturn(0);
        when(mapper.countAmount(DAY)).thenReturn(0);
        when(queries.countTaxRecalcDiffs(any(), any())).thenReturn(0);
        when(queries.incompleteEvents(any())).thenReturn(0);
        when(mapper.summariesUpTo(eq(DAY), anyInt()))
                .thenReturn(List.of(summary(DAY, 0), summary(DAY.minusDays(1), 0)));
        var s = service.snapshot(DAY);
        assertThat(s.zeroDiff()).isTrue();
        verify(mapper).upsertSummary(any());
        assertThat(registry.get("report.recon.zero-diff-streak").gauge().value())
                .isEqualTo(2.0);
        when(queries.incompleteEvents(any())).thenReturn(3);
        var bad = service.snapshot(DAY);
        assertThat(bad.zeroDiff()).isFalse();
        assertThat(bad.eventsIncomplete()).isEqualTo(3);
        assertThat(registry.get("report.recon.total-diffs").gauge().value()).isEqualTo(3.0);
    }

    @Test
    void summaryCountsAllTaxRecalcDiffsBeyondTheDetailLimit() {
        ReconciliationService service = new ReconciliationService(queries, mapper, meters(), CLOCK);
        when(queries.countTaxRecalcDiffs(any(), any())).thenReturn(750);
        when(mapper.summariesUpTo(eq(DAY), anyInt())).thenReturn(List.of());
        var s = service.snapshot(DAY);
        assertThat(s.taxRecalcDiffs()).isEqualTo(750);
        assertThat(s.totalDiffs()).isEqualTo(750);
        verify(queries, never()).taxRecalcDiffs(any(), any());
    }

    @Test
    void dailyViewUsesSnapshotOrComputesLive() {
        ReconciliationService service = new ReconciliationService(queries, mapper, meters(), CLOCK);
        ConsistencyDiffRow c = new ConsistencyDiffRow();
        c.checkNo = 10;
        c.orderNo = "S1";
        c.status = "OPEN";
        c.snapshot = "{}";
        c.createdAt = LocalDateTime.of(2026, 12, 11, 11, 0);
        AmountDiffRow a = new AmountDiffRow();
        a.checkCode = AmountRules.REFUND_FLOW;
        a.parentOrderNo = "P1";
        a.refNo = "R1";
        a.expected = d("5.00");
        a.actual = d("0");
        a.diffAmount = d("-5.00");
        a.status = "OPEN";
        when(mapper.consistencyOf(DAY)).thenReturn(List.of(c));
        when(mapper.amountOf(DAY)).thenReturn(List.of(a));
        when(queries.taxRecalcDiffs(any(), any()))
                .thenReturn(List.of(new CrossModuleQueries.TaxRecalcDiff(
                        "S9", "CO", "COMMITTED", d("6.00"), d("6.20"), d("0.20"))));
        // 汇总计数走 COUNT，不受明细 LIMIT 500 截断（回归：曾用明细列表的 size 计数）
        when(queries.countTaxRecalcDiffs(any(), any())).thenReturn(1);
        when(mapper.summaryOf(DAY)).thenReturn(null);
        when(mapper.countConsistency(DAY)).thenReturn(1);
        when(mapper.countAmount(DAY)).thenReturn(1);
        when(mapper.summariesUpTo(eq(DAY), anyInt())).thenReturn(List.of());
        ReconciliationView live = service.daily(null);
        assertThat(live.businessDay()).isEqualTo(DAY);
        assertThat(live.snapshot()).isFalse();
        assertThat(live.summary().totalDiffs()).isEqualTo(3);
        assertThat(live.zeroDiffStreak()).isZero();
        assertThat(live.streakSince()).isNull();
        assertThat(live.consistencyDiffs()).hasSize(1);
        assertThat(live.amountDiffs().get(0).difference().toPlainString()).isEqualTo("-5.00");
        assertThat(live.taxRecalcDiffs().get(0).difference().toPlainString()).isEqualTo("0.20");
        verify(mapper, never()).upsertSummary(any());

        when(mapper.summaryOf(DAY)).thenReturn(summary(DAY, 0));
        when(mapper.summariesUpTo(eq(DAY), anyInt()))
                .thenReturn(List.of(summary(DAY, 0), summary(DAY.minusDays(1), 0)));
        ReconciliationView saved = service.daily(DAY);
        assertThat(saved.snapshot()).isTrue();
        assertThat(saved.zeroDiffStreak()).isEqualTo(2);
        assertThat(saved.streakSince()).isEqualTo(DAY.minusDays(1));
        assertThat(saved.recent()).hasSize(2);
    }

    @Test
    void financeReportValidatesPeriodAndExportsCsv() {
        FinanceReportService service = new FinanceReportService(queries);
        assertThatThrownBy(() -> service.dailyRevenue(DAY, DAY.minusDays(1)))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ReportError.REPORT_INVALID_PERIOD.name());
        assertThatThrownBy(() -> service.ledgerBalances(null, DAY)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.salesTaxByState(DAY.minusDays(400), DAY, Granularity.DAY))
                .isInstanceOf(BizException.class);

        Instant at = Instant.parse("2026-12-10T18:00:00Z");
        List<PostingLine> postings = new ArrayList<>(List.of(
                new PostingLine(at, "PAY", "BUYER_RECEIPT_SUSPENSE", "D", d("10.00")),
                new PostingLine(at, "PAY", "DEFERRED_REVENUE", "C", d("9.00")),
                new PostingLine(at, "PAY", "SALES_TAX_PAYABLE", "C", d("1.00"))));
        when(queries.postings(any(), any())).thenReturn(postings);
        when(queries.totalsBefore(any()))
                .thenReturn(List.of(
                        new AccountTotal("DEFERRED_REVENUE", d("1.00"), d("4.00")),
                        new AccountTotal("PLATFORM_BANK", d("3.00"), d("0"))));
        when(queries.taxDayTotals(any(), any()))
                .thenReturn(FinanceReports.taxDayTotals(
                        List.of(new TaxLine("S1", "CO", at, false, 1, d("1.00"), d("0"), d("9.00")))));
        when(queries.taxRefunds(any(), any())).thenReturn(List.of());
        when(queries.recalcs(any(), any())).thenReturn(List.of());
        when(queries.orderTotals(any(), any()))
                .thenReturn(List.of(
                        new OrderTotals(at, d("10.00"), d("9.00"), d("0"), d("0"), d("0"), d("1.00"), d("0"), d("0"))));
        when(queries.refundsPaid(any(), any())).thenReturn(List.of());

        CsvFile tax = service.exportCsv(ReportType.SALES_TAX_BY_STATE, DAY, DAY, null);
        assertThat(tax.filename()).isEqualTo("sales-tax-by-state_2026-12-10_2026-12-10.csv");
        assertThat(tax.content()).startsWith("period,state,orders").contains("2026-12,CO,1,9.00,0.00,1.00");
        assertThat(tax.rowCount()).isEqualTo(1);
        assertThat(tax.sha256()).hasSize(64);

        CsvFile revenue = service.exportCsv(ReportType.DAILY_REVENUE_REFUND, DAY, DAY, Granularity.DAY);
        assertThat(revenue.content()).contains("2026-12-10,1,9.00,0.00,0.00,1.00,10.00,9.00");
        assertThat(revenue.content()).contains(",3.00,12.00,USD");

        CsvFile ledger = service.exportCsv(ReportType.LEDGER_BALANCE, DAY, DAY, null);
        assertThat(ledger.content()).contains("DEFERRED_REVENUE,合同负债,-3.00,0.00,9.00,-12.00,USD");
        assertThat(ledger.content()).contains("TOTAL,,,10.00,10.00,0.00,USD");

        postings.remove(0);
        assertThatThrownBy(() -> service.exportCsv(ReportType.LEDGER_BALANCE, DAY, DAY, null))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ReportError.REPORT_LEDGER_UNBALANCED.name());
        assertThat(service.ledgerBalances(DAY, DAY).balanced()).isFalse();
    }

    @Test
    void jobsRunForPreviousBusinessDay() {
        ConsistencyCheckService consistency = mock(ConsistencyCheckService.class);
        AmountCheckService amount = mock(AmountCheckService.class);
        ReconciliationService reconciliation = mock(ReconciliationService.class);
        InventoryReconService inventory = mock(InventoryReconService.class);
        ReportJobs jobs =
                new ReportJobs(consistency, amount, reconciliation, inventory, new JobHeartbeat(registry), CLOCK);
        jobs.consistencyCheck();
        jobs.amountCheck();
        jobs.inventoryRecon();
        jobs.reconSummary();
        verify(consistency, times(1)).run(DAY);
        verify(inventory).run(DAY);
        verify(amount).run(DAY);
        verify(reconciliation).snapshot(DAY);
    }
}
