package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.utc;
import static com.yuanyuan.supply.infrastructure.SupplierRepository.truncate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Webhook 收件箱 supply_inbox。 */
@Repository
public class InboxRepository {

    private final JdbcClient jdbc;

    public InboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record InboxRow(
            long id,
            long supplierId,
            String providerCode,
            String connectionId,
            String dedupKey,
            String topic,
            byte[] payloadEnc,
            String status,
            int attempt,
            Instant receivedAt,
            int version) {}

    /** 写入；去重键已存在返回 false。 */
    public boolean insert(
            long id,
            long supplierId,
            String providerCode,
            String connectionId,
            String dedupKey,
            String topic,
            byte[] payloadEnc,
            int payloadSize,
            Instant receivedAt) {
        return jdbc.sql("""
                                INSERT IGNORE INTO supply_inbox (id, supplier_id, provider_code, connection_id, dedup_key, topic,
                                  payload_enc, payload_size, signature_ok, status, attempt, next_attempt_at, received_at, version)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 'RECEIVED', 0, ?, ?, 0)""")
                        .params(
                                id,
                                supplierId,
                                providerCode,
                                connectionId,
                                truncate(dedupKey, 128),
                                topic,
                                payloadEnc,
                                payloadSize,
                                utc(receivedAt),
                                utc(receivedAt))
                        .update()
                > 0;
    }

    private static InboxRow row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new InboxRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getString("provider_code"),
                rs.getString("connection_id"),
                rs.getString("dedup_key"),
                rs.getString("topic"),
                rs.getBytes("payload_enc"),
                rs.getString("status"),
                rs.getInt("attempt"),
                instant(rs, "received_at"),
                rs.getInt("version"));
    }

    private static final String COLS = "id, supplier_id, provider_code, connection_id, dedup_key, topic, payload_enc,"
            + " status, attempt, received_at, version";

    public List<Long> due(Instant now, int limit) {
        return jdbc.sql("SELECT id FROM supply_inbox WHERE status = 'RECEIVED' AND next_attempt_at <= ?"
                        + " ORDER BY received_at, id LIMIT ?")
                .params(utc(now), limit)
                .query(Long.class)
                .list();
    }

    public Optional<InboxRow> find(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM supply_inbox WHERE id = ?")
                .param(id)
                .query(InboxRepository::row)
                .optional();
    }

    /** 认领一条（推迟 next_attempt_at 作为租约）；0 行 = 别人已认领或已处理。 */
    public int claim(long id, int version, Instant leaseUntil) {
        return jdbc.sql("UPDATE supply_inbox SET next_attempt_at = ?, version = version + 1"
                        + " WHERE id = ? AND version = ? AND status = 'RECEIVED'")
                .params(utc(leaseUntil), id, version)
                .update();
    }

    public void markProcessed(long id, String note, Instant now) {
        jdbc.sql("UPDATE supply_inbox SET status = 'PROCESSED', processed_at = ?, error = ?, next_attempt_at = NULL,"
                        + " version = version + 1 WHERE id = ?")
                .params(utc(now), truncate(note, 255), id)
                .update();
    }

    public void markRetry(long id, String error, Instant next) {
        jdbc.sql("UPDATE supply_inbox SET attempt = attempt + 1, error = ?, next_attempt_at = ?, version = version + 1"
                        + " WHERE id = ?")
                .params(truncate(error, 255), utc(next), id)
                .update();
    }

    public void markFailed(long id, String error, Instant now) {
        jdbc.sql("UPDATE supply_inbox SET status = 'FAILED', attempt = attempt + 1, error = ?, processed_at = ?,"
                        + " next_attempt_at = NULL, version = version + 1 WHERE id = ?")
                .params(truncate(error, 255), utc(now), id)
                .update();
    }

    /** 失败的收件重新排队（异常工单重试）。 */
    public void reset(long id, Instant now) {
        jdbc.sql("UPDATE supply_inbox SET status = 'RECEIVED', attempt = 0, next_attempt_at = ?, processed_at = NULL,"
                        + " version = version + 1 WHERE id = ? AND status = 'FAILED'")
                .params(utc(now), id)
                .update();
    }

    /** 到期删除已处理的入站消息（变更 iteration-5 #842，SupplyInboxRetentionJob）：FAILED、RECEIVED 不删。cutoff 为 UTC。 */
    public int deleteProcessedBefore(java.time.LocalDateTime cutoff, int limit) {
        return jdbc.sql("DELETE FROM supply_inbox WHERE status = 'PROCESSED' AND processed_at < ? LIMIT ?")
                .params(cutoff, limit)
                .update();
    }

    /** 到期删除 FAILED 的入站消息（变更 iteration-5 #842）：保留期更长，期间运营可在后台重新入队。cutoff 为 UTC。 */
    public int deleteFailedBefore(java.time.LocalDateTime cutoff, int limit) {
        return jdbc.sql("DELETE FROM supply_inbox WHERE status = 'FAILED' AND processed_at < ? LIMIT ?")
                .params(cutoff, limit)
                .update();
    }

    /** 某连接各主题最近收到时间（健康看板与 webhook-health 用）。 */
    public record TopicSeen(String topic, Instant lastReceivedAt) {}

    public List<TopicSeen> lastSeen(String connectionId) {
        return jdbc.sql("SELECT topic, MAX(received_at) AS last_at FROM supply_inbox WHERE connection_id = ?"
                        + " AND topic IS NOT NULL GROUP BY topic ORDER BY topic")
                .param(connectionId)
                .query((rs, i) -> new TopicSeen(rs.getString("topic"), instant(rs, "last_at")))
                .list();
    }
}
