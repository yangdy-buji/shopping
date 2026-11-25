package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_contact_email_change：更正邮箱的短留存记录。 */
@Repository("b2bEmailChangeRepository")
public class EmailChangeRepository {

    private static final String COLS = "e.id, e.contact_id, e.old_email_cipher, e.old_email_hash, e.new_email_hash,"
            + " e.old_status, e.old_verified_at, e.notified_at, e.reverted_at, e.created_at";

    /** 还能撤销：没撤销过、没过期，联系人现在的邮箱就是这次更正成的。 */
    private static final String REVERTABLE = " FROM b2b_contact_email_change e JOIN b2b_contact c"
            + " ON c.id = e.contact_id AND c.email_hash = e.new_email_hash"
            + " WHERE e.reverted_at IS NULL AND e.created_at >= :since AND c.status <> 'ANONYMIZED'";

    public record Change(
            long id,
            long contactId,
            byte[] oldEmailCipher,
            String oldEmailHash,
            String newEmailHash,
            String oldStatus,
            LocalDateTime oldVerifiedAt,
            LocalDateTime notifiedAt,
            LocalDateTime revertedAt,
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
            LocalDateTime oldVerifiedAt,
            long operatorId,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_contact_email_change (id, contact_id, old_email_cipher, old_email_hash,"
                        + " new_email_hash, old_status, old_verified_at, operator_id, created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, contactId, oldEmail, oldHash, newHash, oldStatus, oldVerifiedAt, operatorId, now)
                .update();
    }

    public Optional<Change> find(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_contact_email_change e WHERE e.id = ?")
                .param(id)
                .query(Change.class)
                .optional();
    }

    /** 最近一次还能撤销的（当前读；调用方已锁联系人）。 */
    public Optional<Change> lockRevertable(long contactId, LocalDateTime since) {
        return jdbc.sql("SELECT " + COLS + REVERTABLE
                        + " AND e.contact_id = :contact ORDER BY e.created_at DESC, e.id DESC LIMIT 1 FOR UPDATE")
                .param("since", since)
                .param("contact", contactId)
                .query(Change.class)
                .optional();
    }

    /** 还能撤销的联系人 → 最近一次更正的时间。 */
    public Map<Long, LocalDateTime> revertable(Collection<Long> contactIds, LocalDateTime since) {
        Map<Long, LocalDateTime> out = new HashMap<>();
        if (!contactIds.isEmpty()) {
            jdbc.sql("SELECT e.contact_id, MAX(e.created_at)" + REVERTABLE
                            + " AND e.contact_id IN (:ids) GROUP BY e.contact_id")
                    .param("since", since)
                    .param("ids", contactIds)
                    .query((rs, n) -> Map.entry(rs.getLong(1), rs.getObject(2, LocalDateTime.class)))
                    .list()
                    .forEach(e -> out.put(e.getKey(), e.getValue()));
        }
        return out;
    }

    public void markNotified(long id, LocalDateTime now) {
        jdbc.sql("UPDATE b2b_contact_email_change SET notified_at = ? WHERE id = ? AND notified_at IS NULL")
                .params(now, id)
                .update();
    }

    public int markReverted(long id, long staffId, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_contact_email_change SET reverted_at = ?, reverted_by = ?"
                        + " WHERE id = ? AND reverted_at IS NULL")
                .params(now, staffId, id)
                .update();
    }

    public int deleteBefore(LocalDateTime cutoff, int limit) {
        return jdbc.sql("DELETE FROM b2b_contact_email_change WHERE created_at < ? LIMIT ?")
                .params(cutoff, limit)
                .update();
    }
}
