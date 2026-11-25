package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_contact_email_change：更正邮箱的短留存记录。 */
@Repository("b2bEmailChangeRepository")
public class EmailChangeRepository {

    public record Change(
            long id,
            long contactId,
            byte[] oldEmailCipher,
            String oldEmailHash,
            String newEmailHash,
            String oldStatus,
            LocalDateTime notifiedAt,
            LocalDateTime createdAt) {

        @Override
        public String toString() {
            return "Change[" + id + "]";
        }
    }

    private final JdbcClient jdbc;

    public EmailChangeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(
            long id,
            long contactId,
            byte[] oldEmail,
            String oldHash,
            String newHash,
            String oldStatus,
            long operatorId,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_contact_email_change (id, contact_id, old_email_cipher, old_email_hash,"
                        + " new_email_hash, old_status, operator_id, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, contactId, oldEmail, oldHash, newHash, oldStatus, operatorId, now)
                .update();
    }

    public Optional<Change> find(long id) {
        return jdbc.sql("SELECT id, contact_id, old_email_cipher, old_email_hash, new_email_hash, old_status,"
                        + " notified_at, created_at FROM b2b_contact_email_change WHERE id = ?")
                .param(id)
                .query(Change.class)
                .optional();
    }

    /** since 起更正了几次（当前读；调用方已锁联系人）。 */
    public long countSince(long contactId, LocalDateTime since) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM b2b_contact_email_change WHERE contact_id = ? AND created_at >= ? FOR SHARE")
                .params(contactId, since)
                .query(Long.class)
                .single();
    }

    public void markNotified(long id, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_contact_email_change SET notified_at = ? WHERE id = ? AND notified_at IS NULL")
                .params(now, id)
                .update();
    }

    public int deleteBefore(LocalDateTime cutoff, int limit) {
        return jdbc.sql("DELETE FROM b2b_contact_email_change WHERE created_at < ? LIMIT ?")
                .params(cutoff, limit)
                .update();
    }
}
