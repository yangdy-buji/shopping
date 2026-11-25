package com.yuanyuan.chat.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** chat_message、chat_event、chat_summary 的读写。 */
@Repository
public class ChatMessageRepository {

    private static final String COLS =
            "id, session_id, seq, sender, system_code, agent_id, client_message_id, language,"
                    + " text_cipher, masked_text, translations_cipher, original_cipher, citations, created_at";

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
        jdbc.sql("INSERT INTO chat_message (" + COLS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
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

    public boolean sentBy(long sessionId, long agentId) {
        return jdbc.sql("SELECT COUNT(*) FROM chat_message WHERE session_id = ? AND sender = 'AGENT' AND agent_id = ?")
                        .params(sessionId, agentId)
                        .query(Long.class)
                        .single()
                > 0;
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

    /** 该员工改变过会话状态或转交过。 */
    public boolean handledBy(long sessionId, long agentId) {
        return jdbc.sql("SELECT COUNT(*) FROM chat_event WHERE session_id = ? AND actor_type = 'AGENT' AND actor_id = ?"
                                + " AND type IN ('STATUS', 'TRANSFER')")
                        .params(sessionId, agentId)
                        .query(Long.class)
                        .single()
                > 0;
    }

    public Optional<SummaryRow> latestSummary(long sessionId) {
        return jdbc.sql("SELECT version_no, upto_seq, content_cipher, created_at FROM chat_summary WHERE session_id = ?"
                        + " AND content_cipher IS NOT NULL ORDER BY version_no DESC LIMIT 1")
                .param(sessionId)
                .query(SummaryRow.class)
                .optional();
    }
}
