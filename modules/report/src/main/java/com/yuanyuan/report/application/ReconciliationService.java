package com.yuanyuan.report.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.report.api.ReconciliationApi;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.infrastructure.ReportMapper;
import com.yuanyuan.report.infrastructure.ReportMapper.SummaryRow;
import com.yuanyuan.report.infrastructure.readonly.CrossModuleQueries;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 每日对账差异汇总（变更 iteration-4 #25）：四项 = 钱货互锁巡检差异（consistency_diff）、金额一致性差异（amount_check_diff）、
 * 税务补算差异（order_tax_recalc 当日重算且 diff_amount ≠ 0）、事件发布登记超过 5 分钟未完成数（汇总时刻的快照）。
 * 每日汇总任务 report.recon-summary 写 recon_daily_summary；“连续零差异天数”= 从最近一个已汇总业务日往前、逐日连续且四项全为 0 的天数
 * （中间缺一天即中断）。指标 report.recon.total-diffs 与 report.recon.zero-diff-streak。
 */
@Service
public class ReconciliationService implements ReconciliationApi {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);
    static final Duration EVENT_STALE = Duration.ofMinutes(5);
    static final int RECENT = 14;
    /** 连续天数向前最多看的快照数。 */
    static final int STREAK_LOOKBACK = 400;

    private final CrossModuleQueries queries;
    private final ReportMapper mapper;
    private final ObjectProvider<MeterRegistry> meters;
    private final Clock clock;
    private final AtomicLong totalGauge = new AtomicLong();
    private final AtomicLong streakGauge = new AtomicLong();
    private volatile boolean gaugesRegistered;

    ReconciliationService(
            CrossModuleQueries queries, ReportMapper mapper, ObjectProvider<MeterRegistry> meters, Clock clock) {
        this.queries = queries;
        this.mapper = mapper;
        this.meters = meters;
        this.clock = clock;
    }

    /** 汇总并保存一个业务日（可重跑覆盖）。 */
    public DaySummary snapshot(LocalDate businessDay) {
        SummaryRow row = compute(businessDay);
        mapper.upsertSummary(row);
        DaySummary s = view(row);
        int streak = streak(businessDay)[0];
        if (s.zeroDiff()) {
            log.info("reconciliation {} has zero differences, streak={} days", businessDay, streak);
        } else {
            log.error(
                    "reconciliation {} has differences: consistency={} amount={} taxRecalc={} eventsIncomplete={}",
                    businessDay,
                    s.consistencyDiffs(),
                    s.amountDiffs(),
                    s.taxRecalcDiffs(),
                    s.eventsIncomplete());
        }
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            if (!gaugesRegistered) {
                registry.gauge("report.recon.total-diffs", totalGauge);
                registry.gauge("report.recon.zero-diff-streak", streakGauge);
                gaugesRegistered = true;
            }
            totalGauge.set(s.totalDiffs());
            streakGauge.set(streak);
        }
        return s;
    }

    @Override
    public ReconciliationView daily(LocalDate businessDay) {
        LocalDate day = businessDay != null ? businessDay : BusinessDay.previous(clock);
        SummaryRow saved = mapper.summaryOf(day);
        SummaryRow row = saved != null ? saved : compute(day);
        Instant from = BusinessDay.start(day);
        Instant to = BusinessDay.end(day);
        List<ConsistencyDiffView> consistency = mapper.consistencyOf(day).stream()
                .map(r -> new ConsistencyDiffView(r.checkNo, r.orderNo, r.status, r.snapshot, instant(r.createdAt)))
                .toList();
        List<AmountDiffView> amount = mapper.amountOf(day).stream()
                .map(r -> new AmountDiffView(
                        r.checkCode,
                        r.parentOrderNo,
                        r.refNo,
                        usd(r.expected),
                        usd(r.actual),
                        usd(r.diffAmount),
                        r.status,
                        instant(r.createdAt)))
                .toList();
        List<TaxRecalcDiffView> tax = queries.taxRecalcDiffs(from, to).stream()
                .map(t -> new TaxRecalcDiffView(
                        t.orderNo(),
                        t.shipToState(),
                        t.status(),
                        usd(t.estimated()),
                        usd(t.recalculated()),
                        usd(t.difference())))
                .toList();
        int[] streak = streak(day);
        List<DaySummary> recent = mapper.summariesUpTo(day, RECENT).stream()
                .map(ReconciliationService::view)
                .toList();
        return new ReconciliationView(
                day,
                saved != null,
                view(row),
                streak[0],
                streak[0] == 0 ? null : day.minusDays(streak[1]).minusDays(streak[0] - 1L),
                consistency,
                amount,
                tax,
                recent);
    }

    private SummaryRow compute(LocalDate day) {
        Instant now = clock.instant();
        SummaryRow r = new SummaryRow();
        r.businessDay = day;
        r.consistencyDiffs = mapper.countConsistency(day);
        r.amountDiffs = mapper.countAmount(day);
        r.taxRecalcDiffs = queries.countTaxRecalcDiffs(BusinessDay.start(day), BusinessDay.end(day));
        r.eventsIncomplete = queries.incompleteEvents(now.minus(EVENT_STALE));
        r.totalDiffs = r.consistencyDiffs + r.amountDiffs + r.taxRecalcDiffs + r.eventsIncomplete;
        r.zeroDiff = r.totalDiffs == 0;
        r.computedAt = BusinessDay.utc(now);
        return r;
    }

    /**
     * @return [连续零差异天数, 最近一个快照距 day 的天数]：从 day 起往前取快照，第一张快照之后逐日连续且为零差异才计数
     */
    int[] streak(LocalDate day) {
        List<SummaryRow> rows = mapper.summariesUpTo(day, STREAK_LOOKBACK);
        if (rows.isEmpty()) {
            return new int[] {0, 0};
        }
        LocalDate latest = rows.getFirst().businessDay;
        int gap = (int) (day.toEpochDay() - latest.toEpochDay());
        int n = 0;
        LocalDate expected = latest;
        for (SummaryRow r : rows) {
            if (!r.businessDay.equals(expected) || !r.zeroDiff) {
                break;
            }
            n++;
            expected = expected.minusDays(1);
        }
        return new int[] {n, gap};
    }

    private static DaySummary view(SummaryRow r) {
        return new DaySummary(
                r.businessDay,
                r.consistencyDiffs,
                r.amountDiffs,
                r.taxRecalcDiffs,
                r.eventsIncomplete,
                r.totalDiffs,
                r.zeroDiff,
                instant(r.computedAt));
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static Money usd(BigDecimal v) {
        return Money.of(v == null ? BigDecimal.ZERO : v, SiteContext.currency());
    }
}
