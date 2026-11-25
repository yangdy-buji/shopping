package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.OpportunityReportApi;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.infrastructure.OpportunityReportRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityReportRepository.GroupRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OpportunityReportService implements OpportunityReportApi {

    private static final List<OpportunityStatus> FUNNEL = List.of(
            OpportunityStatus.NEW,
            OpportunityStatus.FOLLOWING,
            OpportunityStatus.QUOTED,
            OpportunityStatus.SAMPLING,
            OpportunityStatus.NEGOTIATING,
            OpportunityStatus.WON);

    private final OpportunityReportRepository reports;

    OpportunityReportService(OpportunityReportRepository reports) {
        this.reports = reports;
    }

    /** 几条查询在同一个快照里，数字对得上。 */
    @Override
    @Transactional(readOnly = true)
    public OpportunityStats stats(Instant from, Instant to) {
        LocalDateTime f = LocalDateTime.ofInstant(from, ZoneOffset.UTC);
        LocalDateTime t = LocalDateTime.ofInstant(to, ZoneOffset.UTC);
        List<GroupRow> all = reports.groups(f, t);
        List<GroupRow> sales =
                all.stream().filter(g -> g.queue().equals("SALES")).toList();
        List<Stage> stages = FUNNEL.stream()
                .map(s ->
                        new Stage(s, count(sales, g -> g.status().equals(s.name())), count(sales, g -> reached(g, s))))
                .toList();
        long responded = reports.responded(f, t);
        return new OpportunityStats(
                count(sales, g -> true),
                count(all, g -> true) - count(sales, g -> true),
                stages,
                count(sales, g -> g.status().equals(OpportunityStatus.LOST.name())),
                count(sales, g -> g.status().equals(OpportunityStatus.INVALID.name())),
                Arrays.stream(InquirySource.values())
                        .map(s -> new SourceCount(
                                s,
                                count(sales, g -> g.source().equals(s.name())),
                                count(
                                        sales,
                                        g -> g.source().equals(s.name())
                                                && g.status().equals(OpportunityStatus.WON.name()))))
                        .toList(),
                new FirstResponse(
                        responded,
                        reports.waiting(f, t),
                        percentile(f, t, responded, 0.5),
                        percentile(f, t, responded, 0.9)));
    }

    /** 最近秩。 */
    private Long percentile(LocalDateTime from, LocalDateTime to, long n, double p) {
        return n == 0 ? null : reports.responseSeconds(from, to, Math.max(0, (long) Math.ceil(n * p) - 1));
    }

    private static boolean reached(GroupRow g, OpportunityStatus stage) {
        boolean won = g.status().equals(OpportunityStatus.WON.name());
        return stage == OpportunityStatus.WON ? won : won || g.reached() > FUNNEL.indexOf(stage);
    }

    private static long count(List<GroupRow> rows, Predicate<GroupRow> which) {
        return rows.stream().filter(which).mapToLong(GroupRow::count).sum();
    }
}
