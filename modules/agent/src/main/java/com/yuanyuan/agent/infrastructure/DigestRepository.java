package com.yuanyuan.agent.infrastructure;

import java.time.LocalDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 日报用的本模块统计（平台 SPI 计划 N3）：收件箱与动作记录（agt_inbox_item、agt_action_run，N2 的表）。时间窗为 UTC 的半开区间
 * {@code [from, to)}（调用方按洛杉矶业务日换算）。只计数，不读输入与依据。
 */
@Repository
public class DigestRepository {

    private final JdbcClient jdbc;

    public DigestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param inboxPending 当前待处理（PENDING）的收件箱条目
     * @param inboxCreated 当天新进收件箱、需要人看的条目（不含已自动执行的通知）
     * @param autoExecuted 当天自动执行（L2 / L3）的动作，含之后被撤销的
     * @param approvedExecuted 当天经人批准后执行的动作，含之后被撤销的
     * @param rejected 当天被驳回或忽略的收件箱条目
     * @param rolledBack 当天被撤销的动作
     */
    public record ActionStats(
            long inboxPending,
            long inboxCreated,
            long autoExecuted,
            long approvedExecuted,
            long rejected,
            long rolledBack) {}

    public ActionStats stats(LocalDateTime from, LocalDateTime to) {
        long pending = jdbc.sql("SELECT COUNT(*) FROM agt_inbox_item WHERE status = 'PENDING'")
                .query(Long.class)
                .single();
        long created = jdbc.sql("SELECT COUNT(*) FROM agt_inbox_item WHERE type <> 'EXECUTED'"
                        + " AND created_at >= ? AND created_at < ?")
                .params(from, to)
                .query(Long.class)
                .single();
        long auto = jdbc.sql("SELECT COUNT(*) FROM agt_action_run WHERE executed_at >= ? AND executed_at < ?"
                        + " AND auto_executed = 1")
                .params(from, to)
                .query(Long.class)
                .single();
        long approved = jdbc.sql("SELECT COUNT(*) FROM agt_action_run WHERE executed_at >= ? AND executed_at < ?"
                        + " AND auto_executed = 0")
                .params(from, to)
                .query(Long.class)
                .single();
        long rejected = jdbc.sql("SELECT COUNT(*) FROM agt_inbox_item WHERE status = 'REJECTED'"
                        + " AND decided_at >= ? AND decided_at < ?")
                .params(from, to)
                .query(Long.class)
                .single();
        long rolledBack = jdbc.sql(
                        "SELECT COUNT(*) FROM agt_action_run WHERE rolled_back_at >= ? AND rolled_back_at < ?")
                .params(from, to)
                .query(Long.class)
                .single();
        return new ActionStats(pending, created, auto, approved, rejected, rolledBack);
    }
}
