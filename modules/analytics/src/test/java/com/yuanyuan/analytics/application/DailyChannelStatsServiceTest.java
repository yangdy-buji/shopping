package com.yuanyuan.analytics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.MarginTarget;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository.PackageRow;
import com.yuanyuan.common.Money;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import com.yuanyuan.settlement.api.LedgerQueryApi.JournalView;
import com.yuanyuan.settlement.api.LedgerQueryApi.PostingView;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DailyChannelStatsServiceTest {

    AnalyticsReportRepository repo = mock(AnalyticsReportRepository.class);
    LedgerQueryApi ledger = mock(LedgerQueryApi.class);
    DailyChannelStatsService service = new DailyChannelStatsService(
            repo,
            ledger,
            JsonMapper.builder().build(),
            Clock.fixed(Instant.parse("2026-11-20T18:00:00Z"), ZoneOffset.UTC));

    static JournalView cogs(String pkg, String amount) {
        return new JournalView(
                "J" + pkg,
                "COGS",
                pkg,
                "e-" + pkg,
                "",
                Instant.parse("2026-11-19T18:00:00Z"),
                List.of(
                        new PostingView("SELF_COGS", "D", Money.usd(amount)),
                        new PostingView("INVENTORY_ASSET", "C", Money.usd(amount))));
    }

    @Test
    void marginIsRevenueMinusCogsSplitByWeightWithTailOnLastRow() {
        when(repo.packagesOf("S1")).thenReturn(List.of(new PackageRow("PK1", true), new PackageRow("PK2", true)));
        when(ledger.journalsByBiz("COGS", "PK1")).thenReturn(List.of(cogs("PK1", "6.00")));
        when(ledger.journalsByBiz("COGS", "PK2")).thenReturn(List.of(cogs("PK2", "4.01")));
        when(repo.attributionRowsOf("S1"))
                .thenReturn(List.of(
                        new MarginTarget(1, "LAST_NON_DIRECT", BigDecimal.ONE, new BigDecimal("40.00")),
                        new MarginTarget(2, "LINEAR", new BigDecimal("0.333333"), new BigDecimal("13.33")),
                        new MarginTarget(3, "LINEAR", new BigDecimal("0.333333"), new BigDecimal("13.33")),
                        new MarginTarget(4, "LINEAR", new BigDecimal("0.333334"), new BigDecimal("13.34"))));
        // 洛杉矶 2026-11-19 16:00 = UTC 2026-11-20 00:00
        when(repo.paidAtOf("S1")).thenReturn(LocalDateTime.of(2026, 11, 20, 0, 0));
        assertThat(service.fillMargin("S1")).isEqualTo(LocalDate.of(2026, 11, 19));
        verify(repo).updateMargin(1, new BigDecimal("29.99"));
        // 线性：毛利 29.99 × 0.333333 向下取 9.99、9.99，尾差 10.01
        verify(repo).updateMargin(2, new BigDecimal("9.99"));
        verify(repo).updateMargin(3, new BigDecimal("9.99"));
        verify(repo).updateMargin(4, new BigDecimal("10.01"));
    }

    @Test
    void unknownCostOrUnbookedLedgerLeavesMarginEmpty() {
        when(repo.packagesOf("S2")).thenReturn(List.of(new PackageRow("PK3", false)));
        assertThat(service.fillMargin("S2")).isNull();
        when(repo.packagesOf("S3")).thenReturn(List.of(new PackageRow("PK4", true)));
        when(ledger.journalsByBiz("COGS", "PK4")).thenReturn(List.of());
        assertThat(service.fillMargin("S3")).isNull();
        when(repo.packagesOf("S4")).thenReturn(List.of());
        assertThat(service.fillMargin("S4")).isNull();
        verify(repo, never()).updateMargin(anyLong(), any());
    }

    @Test
    void businessDayStartsAtLosAngelesMidnight() {
        assertThat(DailyChannelStatsService.startOf(LocalDate.of(2026, 11, 19)))
                .isEqualTo(LocalDateTime.of(2026, 11, 19, 8, 0));
        assertThat(DailyChannelStatsService.startOf(LocalDate.of(2026, 7, 1)))
                .isEqualTo(LocalDateTime.of(2026, 7, 1, 7, 0));
        assertThat(service.today()).isEqualTo(LocalDate.of(2026, 11, 20));
    }

    /** 回看期内按游标扫完、每张子单单独处理（全局 review，变更 iteration-5 #860）。 */
    @Test
    void marginFillScansPastAFullBatchAndIsolatesFailures() {
        LocalDateTime t = LocalDateTime.of(2026, 11, 19, 10, 0);
        List<AnalyticsReportRepository.MarginCandidate> first = new java.util.ArrayList<>();
        for (int i = 0; i < DailyChannelStatsService.MARGIN_BATCH; i++) {
            first.add(new AnalyticsReportRepository.MarginCandidate("O" + i, t));
        }
        AnalyticsReportRepository.MarginCandidate last = first.getLast();
        when(repo.ordersAwaitingMargin(any(), any(), org.mockito.ArgumentMatchers.isNull(), anyInt()))
                .thenReturn(first);
        when(repo.ordersAwaitingMargin(any(), any(), org.mockito.ArgumentMatchers.eq(last), anyInt()))
                .thenReturn(List.of(new AnalyticsReportRepository.MarginCandidate("LATE", t.plusHours(1))));
        // 第一张出错、其余成本未知：不影响后面的子单
        when(repo.packagesOf("O0")).thenThrow(new IllegalStateException("boom"));
        when(repo.packagesOf(org.mockito.ArgumentMatchers.argThat(no -> no != null && !no.equals("O0"))))
                .thenReturn(List.of());

        assertThat(service.fillMargins()).isEmpty();
        org.mockito.Mockito.verify(repo).packagesOf("LATE");
    }
}
