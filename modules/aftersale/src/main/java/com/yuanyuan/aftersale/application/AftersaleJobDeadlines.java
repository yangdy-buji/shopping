package com.yuanyuan.aftersale.application;

import com.yuanyuan.common.job.JobDeadlineSupport;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 售后节点超时的大盘支持（变更 iteration-5 #532）。bizNo = 售后单号；重放与 /aftersales/{no}/replay-timeout 同一方法，只是不写售后时间线（审计在大盘接口）。 */
@Component
class AftersaleJobDeadlines implements JobDeadlineSupport {

    private final JdbcClient jdbc;
    private final AftersaleTimeoutService timeouts;

    AftersaleJobDeadlines(JdbcClient jdbc, AftersaleTimeoutService timeouts) {
        this.jdbc = jdbc;
        this.timeouts = timeouts;
    }

    @Override
    public String job() {
        return AftersaleJobs.TIMEOUT;
    }

    @Override
    public Optional<Instant> oldestDue(Instant now) {
        return jdbc.sql(
                        "SELECT MIN(node_deadline_at) FROM aftersale_order WHERE status IN ('INTERCEPTING',"
                                + " 'WAIT_SELLER_AUDIT', 'WAIT_BUYER_RETURN', 'WAIT_SELLER_RECEIVE', 'REJECTED')"
                                + " AND node_deadline_at <= :now AND dispute_hold = 0"
                                // 失败退避中的单不算积压（变更 iteration-5 #839）：它们有自己的失败告警
                                + " AND (timeout_retry_at IS NULL OR timeout_retry_at <= :now) HAVING MIN(node_deadline_at) IS NOT NULL")
                .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                .query(LocalDateTime.class)
                .optional()
                .map(t -> t.toInstant(ZoneOffset.UTC));
    }

    @Override
    public ReplayOutcome replay(String bizNo) {
        Long n = jdbc.sql("SELECT COUNT(*) FROM aftersale_order WHERE aftersale_no = :no")
                .param("no", bizNo)
                .query(Long.class)
                .single();
        if (n == 0) {
            return ReplayOutcome.NOT_FOUND;
        }
        // force = false：与任务同一判定，未到期不动（售后页的按钮才是强制重放）
        String action = timeouts.handle(bizNo, false);
        return action == null || action.isBlank() ? ReplayOutcome.NOT_DUE : ReplayOutcome.EXECUTED;
    }
}
