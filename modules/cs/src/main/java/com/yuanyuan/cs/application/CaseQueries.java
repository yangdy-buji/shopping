package com.yuanyuan.cs.application;

import static com.yuanyuan.cs.application.CsSupport.ldt;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.OpsCaseApi.CaseQueueQuery;
import com.yuanyuan.cs.api.RequesterType;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Component;

/** 工单列表查询（从 CaseService 拆出）：买家“我的工单”与坐席统一队列（按处理时限临近程度排序）。只读。 */
@Component
class CaseQueries {

    private final CaseMapper cases;
    private final Clock clock;

    CaseQueries(CaseMapper cases, Clock clock) {
        this.cases = cases;
        this.clock = clock;
    }

    PageResult<CaseSummaryView> listByRequester(
            long buyerId, List<CaseStatus> statuses, CaseType type, PageQuery page) {
        QueryWrapper<CaseRow> w = new QueryWrapper<CaseRow>()
                .eq("requester_type", RequesterType.BUYER.name())
                .eq("requester_id", buyerId)
                .in(statuses != null && !statuses.isEmpty(), "status", names(statuses))
                .eq(type != null, "`type`", type == null ? null : type.name());
        long total = cases.selectCount(w);
        List<CaseRow> rows =
                cases.selectList(w.orderByDesc("created_at").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(rows.stream().map(CsSupport::summary).toList(), total, page);
    }

    /** 统一队列：按首次响应截止（未响应时）或解决截止升序（越临近越靠前），无截止的排最后。 */
    PageResult<CaseSummaryView> queue(CaseQueueQuery q) {
        PageQuery page = q.page() == null ? new PageQuery(1, 20) : q.page();
        LocalDateTime now = ldt(clock.instant());
        QueryWrapper<CaseRow> w = new QueryWrapper<CaseRow>()
                .eq(q.queue() != null && !q.queue().isBlank(), "queue_code", q.queue())
                .in(q.types() != null && !q.types().isEmpty(), "`type`", names(q.types()))
                .in(q.statuses() != null && !q.statuses().isEmpty(), "status", names(q.statuses()))
                .eq(q.assigneeId() != null, "assignee_id", q.assigneeId());
        if (q.statuses() == null || q.statuses().isEmpty()) {
            w.notIn("status", List.of(CaseStatus.CLOSED.name()));
        }
        String deadline = "COALESCE(sla_first_response_at, sla_resolve_at)";
        if ("BREACHED".equals(q.sla())) {
            w.apply(deadline + " < {0}", now);
        } else if ("ESCALATED".equals(q.sla())) {
            w.gt("escalation_level", 0);
            w.notIn("status", List.of(CaseStatus.RESOLVED.name(), CaseStatus.CLOSED.name()));
        } else if ("BREACHING".equals(q.sla())) {
            w.apply(deadline + " >= {0} AND " + deadline + " < {1}", now, now.plusHours(2));
        }
        if (q.keyword() != null && !q.keyword().isBlank()) {
            String k = q.keyword().trim();
            w.and(x -> x.eq("case_no", k)
                    .or()
                    .eq("order_no", k)
                    .or()
                    .eq("aftersale_no", k)
                    .or()
                    .like("subject", k));
        }
        long total = cases.selectCount(w);
        List<CaseRow> rows = cases.selectList(w.last("ORDER BY " + deadline + " IS NULL, " + deadline
                + ", created_at LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(rows.stream().map(CsSupport::summary).toList(), total, page);
    }

    private static List<String> names(List<? extends Enum<?>> values) {
        return values == null ? List.of() : values.stream().map(Enum::name).toList();
    }
}
