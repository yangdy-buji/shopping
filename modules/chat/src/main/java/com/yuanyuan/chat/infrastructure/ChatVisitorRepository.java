package com.yuanyuan.chat.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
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

    /** 只绑定还没有联系人的。 */
    public boolean bind(long id, long contactId, LocalDateTime now) {
        return jdbc.sql("UPDATE chat_visitor SET contact_id = ?, updated_at = ? WHERE id = ? AND contact_id IS NULL")
                        .params(contactId, now, id)
                        .update()
                == 1;
    }

    public void extend(long id, LocalDateTime expiresAt, LocalDateTime now) {
        jdbc.sql("UPDATE chat_visitor SET expires_at = ?, updated_at = ? WHERE id = ?")
                .params(expiresAt, now, id)
                .update();
    }

    public List<Long> idsOfContact(long contactId) {
        return jdbc.sql("SELECT id FROM chat_visitor WHERE contact_id = ?")
                .param(contactId)
                .query(Long.class)
                .list();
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
