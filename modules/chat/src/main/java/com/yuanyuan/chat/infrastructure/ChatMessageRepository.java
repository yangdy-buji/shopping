package com.yuanyuan.chat.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** chat_message、chat_event、chat_summary 的读写。 */
@Repository
public class ChatMessageRepository {

    private static final String COLS =
            "id, session_id, seq, sender, system_code, agent_id, client_message_id, language,"
                    + " text_cipher, masked_text, translations_cipher, original_cipher, citations, translation_failed, created_at";

    /** 最后接待某会话的员工；%s 换成会话 id 的表达式。 */
    static final String LAST_AGENT = "SELECT e.actor_id FROM chat_event e WHERE e.session_id = %s"
            + " AND e.actor_type = 'AGENT' AND ((e.type = 'STATUS' AND e.to_status = 'HUMAN_ACTIVE')"
            + " OR (e.type = 'TRANSFER' AND e.reason = 'IN')) ORDER BY e.created_at DESC, e.id DESC LIMIT 1";

    private final JdbcClient jdbc;

    public ChatMessageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record MessageRow(
            long id,
            long sessionId,
            int seq,
            String sender,
            String systemCode,
            Long agentId,
            String clientMessageId,
            String language,
            byte[] textCipher,
            String maskedText,
            byte[] translationsCipher,
            byte[] originalCipher,
            String citations,
            boolean translationFailed,
            LocalDateTime createdAt) {}

    public record EventRow(
            String type,
            String fromStatus,
            String toStatus,
            String reason,
            String actorType,
            Long actorId,
            LocalDateTime createdAt) {}

    public record SummaryRow(int versionNo, int uptoSeq, byte[] contentCipher, LocalDateTime createdAt) {}

    public void insert(MessageRow m) {
        jdbc.sql("INSERT INTO chat_message (" + COLS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        m.id(),
                        m.sessionId(),
                        m.seq(),
                        m.sender(),
                        m.systemCode(),
                        m.agentId(),
                        m.clientMessageId(),
                        m.language(),
                        m.textCipher(),
                        m.maskedText(),
                        m.translationsCipher(),
                        m.originalCipher(),
                        m.citations(),
                        m.translationFailed(),
                        m.createdAt())
                .update();
    }

    public Optional<MessageRow> findByClientId(long sessionId, String sender, String clientMessageId) {
        return jdbc.sql("SELECT " + COLS
                        + " FROM chat_message WHERE session_id = ? AND sender = ? AND client_message_id = ?")
                .params(sessionId, sender, clientMessageId)
                .query(MessageRow.class)
                .optional();
    }

    public List<MessageRow> after(long sessionId, int seq, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM chat_message WHERE session_id = ? AND seq > ? ORDER BY seq LIMIT ?")
                .params(sessionId, seq, limit)
                .query(MessageRow.class)
                .list();
    }

    /** 最近的若干条（不含系统消息与已清空的），按序号升序。 */
    public List<MessageRow> recent(long sessionId, int limit) {
        return jdbc.sql(
                        "SELECT " + COLS + " FROM (SELECT " + COLS + " FROM chat_message WHERE session_id = ?"
                                + " AND sender <> 'SYSTEM' AND text_cipher IS NOT NULL ORDER BY seq DESC LIMIT ?) t ORDER BY seq")
                .params(sessionId, limit)
                .query(MessageRow.class)
                .list();
    }

    /** 序号不大于 uptoSeq、在 rev 之后补写过译文（或标注失败）的消息。 */
    public List<MessageRow> translatedAfter(long sessionId, int rev, int uptoSeq, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM (SELECT " + COLS + " FROM chat_message WHERE session_id = ?"
                        + " AND translation_rev > ? AND seq <= ? ORDER BY seq DESC LIMIT ?) t ORDER BY seq")
                .params(sessionId, rev, uptoSeq, limit)
                .query(MessageRow.class)
                .list();
    }

    /** 补写译文；已有译文或已匿名化的不动。cipher 为 null 表示标注失败。 */
    public boolean saveTranslation(long id, byte[] cipher, int rev) {
        return jdbc.sql("UPDATE chat_message SET translations_cipher = ?, translation_failed = ?, translation_rev = ?"
                                + " WHERE id = ? AND text_cipher IS NOT NULL AND translations_cipher IS NULL")
                        .params(cipher, cipher == null ? 1 : 0, rev, id)
                        .update()
                == 1;
    }

    /** 各会话里人说的与 AI 说的话的条数（不含系统消息）；一条都没有的不在结果里。 */
    public Map<Long, Integer> spokenCounts(Collection<Long> sessionIds) {
        Map<Long, Integer> out = new HashMap<>();
        if (!sessionIds.isEmpty()) {
            String marks = String.join(",", Collections.nCopies(sessionIds.size(), "?"));
            jdbc.sql("SELECT session_id, COUNT(*) FROM chat_message WHERE session_id IN (" + marks
                            + ") AND sender <> 'SYSTEM' GROUP BY session_id")
                    .params(List.copyOf(sessionIds))
                    .query((rs, n) -> Map.entry(rs.getLong(1), rs.getInt(2)))
                    .list()
                    .forEach(e -> out.put(e.getKey(), e.getValue()));
        }
        return out;
    }

    /** 清正文、译文、掩码文与引用，保留发送者、序号与时间。 */
    public void anonymize(long sessionId) {
        jdbc.sql("UPDATE chat_message SET text_cipher = NULL, masked_text = NULL, translations_cipher = NULL,"
                        + " original_cipher = NULL, citations = NULL, client_message_id = NULL WHERE session_id = ?")
                .param(sessionId)
                .update();
        jdbc.sql("UPDATE chat_summary SET content_cipher = NULL WHERE session_id = ?")
                .param(sessionId)
                .update();
    }

    public void deleteAll(long sessionId) {
        jdbc.sql("DELETE FROM chat_message WHERE session_id = ?")
                .param(sessionId)
                .update();
        jdbc.sql("DELETE FROM chat_event WHERE session_id = ?").param(sessionId).update();
        jdbc.sql("DELETE FROM chat_summary WHERE session_id = ?")
                .param(sessionId)
                .update();
    }

    public void insertEvent(
            long id,
            long sessionId,
            String type,
            String from,
            String to,
            String reason,
            String actorType,
            Long actorId,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO chat_event (id, session_id, type, from_status, to_status, reason, actor_type, actor_id,"
                        + " created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, sessionId, type, from, to, reason, actorType, actorId, now)
                .update();
    }

    public List<EventRow> events(long sessionId) {
        return jdbc.sql("SELECT type, from_status, to_status, reason, actor_type, actor_id, created_at FROM chat_event"
                        + " WHERE session_id = ? ORDER BY created_at, id")
                .param(sessionId)
                .query(EventRow.class)
                .list();
    }

    /** 最后接待这个会话的员工（最近一次接起、接管或转入）；没有人工接待过为空。 */
    public Optional<Long> lastAgent(long sessionId) {
        return jdbc.sql(LAST_AGENT.formatted("?"))
                .param(sessionId)
                .query(Long.class)
                .optional();
    }

    public void insertSummary(long id, long sessionId, int versionNo, int uptoSeq, byte[] content, LocalDateTime now) {
        jdbc.sql("INSERT INTO chat_summary (id, session_id, version_no, upto_seq, content_cipher, created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)")
                .params(id, sessionId, versionNo, uptoSeq, content, now)
                .update();
    }

    public List<SummaryRow> summaries(long sessionId) {
        return jdbc.sql("SELECT version_no, upto_seq, content_cipher, created_at FROM chat_summary WHERE session_id = ?"
                        + " AND content_cipher IS NOT NULL ORDER BY version_no DESC")
                .param(sessionId)
                .query(SummaryRow.class)
                .list();
    }

    /** 已有的最大版本号（含已匿名化的）。 */
    public int maxSummaryVersion(long sessionId) {
        return jdbc.sql("SELECT COALESCE(MAX(version_no), 0) FROM chat_summary WHERE session_id = ?")
                .param(sessionId)
                .query(Integer.class)
                .single();
    }

    public Optional<SummaryRow> latestSummary(long sessionId) {
        return jdbc.sql("SELECT version_no, upto_seq, content_cipher, created_at FROM chat_summary WHERE session_id = ?"
                        + " AND content_cipher IS NOT NULL ORDER BY version_no DESC LIMIT 1")
                .param(sessionId)
                .query(SummaryRow.class)
                .optional();
    }
}
