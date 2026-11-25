package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 商机统计，只读。 */
@Repository("b2bOpportunityReportRepository")
public class OpportunityReportRepository {

    private static final String STAGES = "'NEW', 'FOLLOWING', 'QUOTED', 'SAMPLING', 'NEGOTIATING'";

    private static final String RESPONSE_WHERE = " FROM b2b_opportunity o WHERE o.created_at >= ? AND o.created_at < ?"
            + " AND o.merged_into IS NULL AND o.queue = 'SALES' AND o.source <> 'MANUAL'";

    private final JdbcClient jdbc;

    public OpportunityReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @param reached 到过的最靠后的一段（1 = NEW … 5 = NEGOTIATING），并进来的时间线不算 */
    public record GroupRow(String queue, String source, String status, int reached, long count) {}

    public List<GroupRow> groups(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("SELECT t.queue, t.source, t.status, t.reached, COUNT(*) AS count FROM ("
                        + "SELECT o.queue, o.source, o.status, GREATEST(1, FIELD(o.status, " + STAGES + "),"
                        + " COALESCE((SELECT MAX(GREATEST(FIELD(COALESCE(e.from_status, ''), " + STAGES
                        + "), FIELD(COALESCE(e.to_status, ''), " + STAGES + "))) FROM b2b_opportunity_event e"
                        + " WHERE e.opportunity_id = o.id AND e.type = 'STATUS' AND e.origin_opportunity_id IS NULL), 0))"
                        + " AS reached FROM b2b_opportunity o WHERE o.created_at >= ? AND o.created_at < ?"
                        + " AND o.merged_into IS NULL) t GROUP BY t.queue, t.source, t.status, t.reached")
                .params(from, to)
                .query(GroupRow.class)
                .list();
    }

    public long responded(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("SELECT COUNT(*)" + RESPONSE_WHERE + " AND o.first_followed_at IS NOT NULL")
                .params(from, to)
                .query(Long.class)
                .single();
    }

    public long waiting(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("SELECT COUNT(*)" + RESPONSE_WHERE
                        + " AND o.first_followed_at IS NULL AND o.status NOT IN ('WON', 'LOST', 'INVALID')")
                .params(from, to)
                .query(Long.class)
                .single();
    }

    /** 首次跟进用时从短到长的第 index 个（从 0 起），秒。 */
    public long responseSeconds(LocalDateTime from, LocalDateTime to, long index) {
        return jdbc.sql("SELECT GREATEST(0, TIMESTAMPDIFF(SECOND, o.created_at, o.first_followed_at)) AS s"
                        + RESPONSE_WHERE + " AND o.first_followed_at IS NOT NULL ORDER BY s LIMIT 1 OFFSET ?")
                .params(from, to, index)
                .query(Long.class)
                .single();
    }
}
