package com.yuanyuan.analytics.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 漏斗事件发件箱 ana_event_outbox（V202612229326，平台 SPI K2）的读写；时间参数一律 UTC LocalDateTime。 */
@Repository
public class EventOutboxRepository {

    public static final String PENDING = "PENDING";
    public static final String SENT = "SENT";
    public static final String DROPPED = "DROPPED";

    private final JdbcClient jdbc;

    public EventOutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param propertiesJson 已清洗属性的 JSON
     */
    public record OutboxRow(
            long id,
            String eventId,
            String name,
            String distinctId,
            String anonId,
            Long userId,
            String bizNo,
            String propertiesJson,
            LocalDateTime occurredAt,
            String status,
            int attempts,
            LocalDateTime firstFailedAt) {}

    /** 写入一条待发事件；同一 event_id 已存在时不写（重放、去重键相同）。返回是否写入。 */
    public boolean insert(OutboxRow r, LocalDateTime now) {
        return jdbc.sql("""
                        INSERT IGNORE INTO ana_event_outbox (id, event_id, name, distinct_id, anon_id, user_id, biz_no, properties,
                          occurred_at, status, attempts, next_attempt_at, created_at, updated_at)
                        VALUES (:id, :eventId, :name, :distinct, :anon, :user, :biz, CAST(:props AS JSON), :at, 'PENDING', 0, :now, :now, :now)""")
                        .param("id", r.id())
                        .param("eventId", r.eventId())
                        .param("name", r.name())
                        .param("distinct", r.distinctId())
                        .param("anon", r.anonId())
                        .param("user", r.userId())
                        .param("biz", r.bizNo())
                        .param("props", r.propertiesJson())
                        .param("at", r.occurredAt())
                        .param("now", now)
                        .update()
                > 0;
    }

    /** 到期的待发事件（按到期时间、id 排序）。 */
    public List<OutboxRow> due(LocalDateTime now, int limit) {
        return jdbc.sql("""
                        SELECT id, event_id, name, distinct_id, anon_id, user_id, biz_no, CAST(properties AS CHAR) AS props,
                          occurred_at, status, attempts, first_failed_at
                        FROM ana_event_outbox WHERE status = 'PENDING' AND next_attempt_at <= ?
                        ORDER BY next_attempt_at, id LIMIT ?""")
                .params(now, limit)
                .query((rs, i) -> new OutboxRow(
                        rs.getLong("id"),
                        rs.getString("event_id"),
                        rs.getString("name"),
                        rs.getString("distinct_id"),
                        rs.getString("anon_id"),
                        (Long) rs.getObject("user_id", Long.class),
                        rs.getString("biz_no"),
                        rs.getString("props"),
                        rs.getObject("occurred_at", LocalDateTime.class),
                        rs.getString("status"),
                        rs.getInt("attempts"),
                        rs.getObject("first_failed_at", LocalDateTime.class)))
                .list();
    }

    public void markSent(List<Long> ids, LocalDateTime now) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.sql(
                        "UPDATE ana_event_outbox SET status = 'SENT', sent_at = :now, attempts = attempts + 1, updated_at = :now,"
                                + " last_error = NULL WHERE id IN (:ids) AND status = 'PENDING'")
                .param("now", now)
                .param("ids", ids)
                .update();
    }

    public void markDropped(List<Long> ids, String reason, LocalDateTime now) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.sql("UPDATE ana_event_outbox SET status = 'DROPPED', last_error = :reason, updated_at = :now"
                        + " WHERE id IN (:ids) AND status = 'PENDING'")
                .param("reason", truncate(reason))
                .param("now", now)
                .param("ids", ids)
                .update();
    }

    /** 按业务号放弃还没发出的事件（测试单）。 */
    public int dropPendingOf(String bizNo, String reason, LocalDateTime now) {
        return jdbc.sql("UPDATE ana_event_outbox SET status = 'DROPPED', last_error = :reason, updated_at = :now"
                        + " WHERE biz_no = :biz AND status = 'PENDING'")
                .param("reason", truncate(reason))
                .param("now", now)
                .param("biz", bizNo)
                .update();
    }

    /** 本次失败：次数 + 1、下次时间；本轮连续失败的起点只在第一次失败时记。 */
    public void markFailed(List<Long> ids, String error, LocalDateTime next, LocalDateTime now) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.sql("UPDATE ana_event_outbox SET attempts = attempts + 1, next_attempt_at = :next,"
                        + " first_failed_at = COALESCE(first_failed_at, :now), last_error = :error, updated_at = :now"
                        + " WHERE id IN (:ids) AND status = 'PENDING'")
                .param("next", next)
                .param("now", now)
                .param("error", truncate(error))
                .param("ids", ids)
                .update();
    }

    /** 不计失败次数地推迟（额度用尽、开关或提供方暂不可用）。 */
    public void postpone(List<Long> ids, LocalDateTime next, String reason, LocalDateTime now) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.sql("UPDATE ana_event_outbox SET next_attempt_at = :next, last_error = :reason, updated_at = :now"
                        + " WHERE id IN (:ids) AND status = 'PENDING'")
                .param("next", next)
                .param("reason", truncate(reason))
                .param("now", now)
                .param("ids", ids)
                .update();
    }

    /** 同一单号上某事件最早的发生时间（order_shipped 的 hours_since_paid 取 order_paid 的时间）。 */
    public Optional<LocalDateTime> occurredAtOf(String bizNo, String name) {
        return jdbc.sql("SELECT MIN(occurred_at) FROM ana_event_outbox WHERE biz_no = ? AND name = ?")
                .params(bizNo, name)
                .query(LocalDateTime.class)
                .optional();
    }

    /** 该用户最近一次登录关联（$identify）的匿名访客 id。 */
    public Optional<String> latestIdentifiedAnon(long userId) {
        return jdbc.sql(
                        "SELECT anon_id FROM ana_event_outbox WHERE user_id = ? AND name = '$identify' AND anon_id IS NOT NULL"
                                + " ORDER BY id DESC LIMIT 1")
                .param(userId)
                .query(String.class)
                .optional();
    }

    /** 清理已发送与已放弃的旧行（每次最多 limit 行）。 */
    public int purgeFinishedBefore(LocalDateTime cutoff, int limit) {
        return jdbc.sql("DELETE FROM ana_event_outbox WHERE status IN ('SENT', 'DROPPED') AND updated_at < ? LIMIT ?")
                .params(cutoff, limit)
                .update();
    }

    /** 某状态的行数（测试与运维核对用）。 */
    public long count(String status) {
        return jdbc.sql("SELECT COUNT(*) FROM ana_event_outbox WHERE status = ?")
                .param(status)
                .query(Long.class)
                .single();
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 255 ? s : s.substring(0, 255);
    }
}
