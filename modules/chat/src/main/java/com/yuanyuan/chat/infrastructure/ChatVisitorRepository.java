package com.yuanyuan.chat.infrastructure;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** chat_visitor 的读写；只有令牌的 HMAC。 */
@Repository
public class ChatVisitorRepository {

    private final JdbcClient jdbc;

    public ChatVisitorRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record VisitorRow(long id, Long contactId, LocalDateTime expiresAt) {}

    public Optional<VisitorRow> find(String tokenHash, LocalDateTime now, boolean lock) {
        return jdbc.sql("SELECT id, contact_id, expires_at FROM chat_visitor WHERE token_hash = ? AND expires_at > ?"
                        + (lock ? " FOR UPDATE" : ""))
                .params(tokenHash, now)
                .query(VisitorRow.class)
                .optional();
    }

    public void insert(long id, String tokenHash, Long contactId, LocalDateTime expiresAt, LocalDateTime now) {
        jdbc.sql("INSERT INTO chat_visitor (id, token_hash, contact_id, expires_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)")
                .params(id, tokenHash, contactId, expiresAt, now, now)
                .update();
    }

    /** 绑定联系人并换发令牌：旧哈希立即作废。只绑定还没有联系人的。 */
    public boolean bind(long id, long contactId, String newTokenHash, LocalDateTime expiresAt, LocalDateTime now) {
        return jdbc.sql("UPDATE chat_visitor SET contact_id = ?, token_hash = ?, expires_at = ?, updated_at = ?"
                                + " WHERE id = ? AND contact_id IS NULL")
                        .params(contactId, newTokenHash, expiresAt, now, id)
                        .update()
                == 1;
    }

    public void extend(long id, LocalDateTime expiresAt, LocalDateTime now) {
        jdbc.sql("UPDATE chat_visitor SET expires_at = ?, updated_at = ? WHERE id = ?")
                .params(expiresAt, now, id)
                .update();
    }

    /** 当日 AI 轮数加一；到上限返回 false。行已不在（过期清理、匿名化）不限。 */
    public boolean countAiTurn(long id, LocalDate today, int max) {
        int n = jdbc.sql("UPDATE chat_visitor SET ai_turns = IF(ai_on <=> ?, ai_turns + 1, 1), ai_on = ?"
                        + " WHERE id = ? AND (NOT (ai_on <=> ?) OR ai_turns < ?)")
                .params(today, today, id, today, max)
                .update();
        return n == 1
                || jdbc.sql("SELECT COUNT(*) FROM chat_visitor WHERE id = ?")
                                .param(id)
                                .query(Long.class)
                                .single()
                        == 0;
    }

    /** 同一联系人名下各访客凭证当日的 AI 轮数合计。 */
    public int aiTurnsOfContact(long contactId, LocalDate today) {
        return jdbc.sql("SELECT COALESCE(SUM(ai_turns), 0) FROM chat_visitor WHERE contact_id = ? AND ai_on = ?")
                .params(contactId, today)
                .query(Integer.class)
                .single();
    }

    public void deleteByHash(String tokenHash) {
        jdbc.sql("DELETE FROM chat_visitor WHERE token_hash = ?")
                .param(tokenHash)
                .update();
    }

    /** 作废该联系人的访客凭证。 */
    public void deleteOfContact(long contactId) {
        jdbc.sql("DELETE FROM chat_visitor WHERE contact_id = ?")
                .param(contactId)
                .update();
    }

    public int deleteExpired(LocalDateTime now, int limit) {
        return jdbc.sql("DELETE FROM chat_visitor WHERE expires_at <= ? LIMIT ?")
                .params(now, limit)
                .update();
    }
}
