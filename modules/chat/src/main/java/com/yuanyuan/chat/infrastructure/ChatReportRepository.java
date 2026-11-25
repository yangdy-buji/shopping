package com.yuanyuan.chat.infrastructure;

import java.time.LocalDateTime;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 会话统计，只读。 */
@Repository
public class ChatReportRepository {

    /** 已转人工：触发过转人工（handoff_round），或从 AI 转去排队、人工、留言。 */
    private static final String SQL = """
            SELECT COUNT(*) AS sessions,
                   COALESCE(SUM(ai_in), 0) AS ai_sessions,
                   COALESCE(SUM(ai_answered), 0) AS ai_answered,
                   COALESCE(SUM(ai_answered AND status = 'CLOSED' AND NOT handed AND NOT human AND NOT followup), 0) AS ai_resolved,
                   COALESCE(SUM(ai_in AND handed), 0) AS handed_off,
                   COALESCE(SUM(left_message), 0) AS messages_left,
                   COALESCE(SUM(review_flagged), 0) AS review_flagged,
                   COALESCE(SUM(review_no_verdict), 0) AS review_no_verdict,
                   COALESCE(SUM(fixed_replies), 0) AS fixed_replies
              FROM (
            SELECT status, ai_in, handed, human, followup, left_message, review_flagged, review_no_verdict, fixed_replies,
                   ai_messages > fixed_replies AS ai_answered
              FROM (
                SELECT s.status,
                       EXISTS (SELECT 1 FROM chat_event e WHERE e.session_id = s.id AND e.type = 'STATUS'
                                  AND e.to_status = 'AI_ACTIVE') AS ai_in,
                       (SELECT COUNT(*) FROM chat_message m WHERE m.session_id = s.id AND m.sender = 'AI') AS ai_messages,
                       (SELECT COUNT(*) FROM chat_event e WHERE e.session_id = s.id AND e.type = 'AI'
                           AND e.reason IN ('BLOCKED', 'REFUSED', 'PII', 'INVALID_OUTPUT')) AS fixed_replies,
                       (SELECT COUNT(*) FROM chat_event e WHERE e.session_id = s.id AND e.type = 'AI_REVIEW'
                           AND e.reason = 'FLAGGED') AS review_flagged,
                       (SELECT COUNT(*) FROM chat_event e WHERE e.session_id = s.id AND e.type = 'AI_REVIEW'
                           AND e.reason = 'NO_VERDICT') AS review_no_verdict,
                       (s.handoff_round IS NOT NULL
                         OR EXISTS (SELECT 1 FROM chat_event e WHERE e.session_id = s.id AND e.type = 'STATUS'
                              AND e.from_status = 'AI_ACTIVE'
                              AND e.to_status IN ('WAITING_HUMAN', 'HUMAN_ACTIVE', 'MESSAGE_ONLY'))) AS handed,
                       EXISTS (SELECT 1 FROM chat_message m WHERE m.session_id = s.id AND m.sender = 'AGENT') AS human,
                       EXISTS (SELECT 1 FROM chat_event e WHERE e.session_id = s.id AND e.type = 'FOLLOWUP'
                                  AND e.reason <> 'CLEARED') AS followup,
                       EXISTS (SELECT 1 FROM chat_event e WHERE e.session_id = s.id AND e.type = 'FOLLOWUP'
                                  AND e.reason IN ('MESSAGE_LEFT', 'UNANSWERED')) AS left_message
                  FROM chat_session s
                 WHERE s.created_at >= ? AND s.created_at < ? AND s.buyer_msg_count > 0) x) t
            """;

    private final JdbcClient jdbc;

    public ChatReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record StatsRow(
            long sessions,
            long aiSessions,
            long aiAnswered,
            long aiResolved,
            long handedOff,
            long messagesLeft,
            long reviewFlagged,
            long reviewNoVerdict,
            long fixedReplies) {}

    public StatsRow stats(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql(SQL).params(from, to).query(StatsRow.class).single();
    }
}
