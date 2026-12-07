package com.yuanyuan.common.event;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * 事件发布登记的死信与分批清理（变更 iteration-5 #822；表 EVENT_PUBLICATION、event_publication_dead，归属 infra）。
 *
 * <ul>
 *   <li>放弃：补投到上限仍未完成的登记从 EVENT_PUBLICATION 移到 event_publication_dead（worker 的 EventPublicationMaintenanceJob 调用）
 *   <li>查看与重投：管理后台（web 角色）列出死信、把一条放回 EVENT_PUBLICATION，补投任务下一轮投出
 *   <li>清理：已完成的登记与已重投的死信痕迹按批删除，每批一条语句一个事务
 * </ul>
 *
 * 放在 shop-common：两张表都是 infra 表（只有 shop-common / shop-app 可以访问），而 worker 与 web 两个角色都要用。
 * 列表与日志都不带 serialized_event（事件正文可能含个人信息）。
 */
public class EventDeadLetterStore {

    /** 每批最多移走的条数。 */
    public static final int MOVE_BATCH = 200;

    private static final String COLUMNS =
            "id, listener_id, event_type, serialized_event, publication_date, completion_date, status,"
                    + " completion_attempts, last_resubmission_date";

    private final JdbcClient jdbc;

    public EventDeadLetterStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 一条被移走的登记（只有监听器与事件类型，用于日志）。 */
    public record Moved(String id, String listenerId, String eventType) {}

    /**
     * @param attempts 被放弃时的尝试次数
     * @param requeuedCount 被手动重投过几次
     * @param requeuedAt 最近一次重投时间；空 = 待处理
     */
    public record DeadLetter(
            String id,
            String listenerId,
            String eventType,
            Instant publishedAt,
            Instant deadAt,
            int attempts,
            int requeuedCount,
            Instant requeuedAt) {}

    public enum RequeueOutcome {
        REQUEUED,
        NOT_FOUND,
        /** 已经重投过、还没有再次被放弃（含并发重投里后到的那个）。 */
        ALREADY_REQUEUED
    }

    /**
     * 移走一批：未完成且尝试次数 ≥ giveUpAttempts 的登记插入死信表并从登记表删除（同一事务，最多 {@link #MOVE_BATCH} 条）。
     * 正在投递的不动（状态 PROCESSING / RESUBMITTED 且最近一次补投在 inFlightGrace 之内）：否则监听器这次成功了却找不到登记可标完成，
     * 死信里留下一条其实已处理的记录；超过 inFlightGrace 仍是这两个状态的按进程中断处理，照常移走。
     * 重投后再次被放弃的更新死信表里的同一行（重投次数保留）。
     *
     * @return 本批移走的登记；空 = 没有可移的
     */
    @Transactional
    public List<Moved> moveExhausted(int giveUpAttempts, Duration inFlightGrace) {
        List<Moved> batch = jdbc.sql("""
                        SELECT id, listener_id, event_type
                        FROM EVENT_PUBLICATION
                        WHERE completion_date IS NULL
                          AND completion_attempts >= :attempts
                          AND (status IS NULL
                               OR status NOT IN ('PROCESSING', 'RESUBMITTED')
                               OR last_resubmission_date IS NULL
                               OR last_resubmission_date < NOW(6) - INTERVAL :grace SECOND)
                        ORDER BY publication_date
                        LIMIT :limit
                        FOR UPDATE SKIP LOCKED""")
                .param("attempts", giveUpAttempts)
                .param("grace", Math.max(0, inFlightGrace.toSeconds()))
                .param("limit", MOVE_BATCH)
                .query((rs, i) ->
                        new Moved(rs.getString("id"), rs.getString("listener_id"), rs.getString("event_type")))
                .list();
        if (batch.isEmpty()) {
            return batch;
        }
        List<String> ids = batch.stream().map(Moved::id).toList();
        // 重投过又被放弃的：更新原行
        jdbc.sql("""
                        UPDATE event_publication_dead d
                        JOIN EVENT_PUBLICATION p ON p.id = d.id
                        SET d.status = p.status,
                            d.completion_attempts = p.completion_attempts,
                            d.last_resubmission_date = p.last_resubmission_date,
                            d.dead_at = UTC_TIMESTAMP(3),
                            d.requeued_at = NULL
                        WHERE p.id IN (:ids)""").param("ids", ids).update();
        jdbc.sql("INSERT INTO event_publication_dead (" + COLUMNS + ", dead_at, requeued_count, requeued_at)"
                        + " SELECT " + COLUMNS + ", UTC_TIMESTAMP(3), 0, NULL"
                        + " FROM EVENT_PUBLICATION p"
                        + " WHERE p.id IN (:ids)"
                        + " AND NOT EXISTS (SELECT 1 FROM event_publication_dead d WHERE d.id = p.id)")
                .param("ids", ids)
                .update();
        jdbc.sql("DELETE FROM EVENT_PUBLICATION WHERE id IN (:ids)")
                .param("ids", ids)
                .update();
        return batch;
    }

    /** 死信列表，最近被放弃的在前（待处理与已重投的都列出，由 requeuedAt 区分）。 */
    @Transactional(readOnly = true)
    public PageResult<DeadLetter> list(PageQuery page) {
        long total = jdbc.sql("SELECT COUNT(*) FROM event_publication_dead")
                .query(Long.class)
                .single();
        List<DeadLetter> items = jdbc.sql("""
                        SELECT id, listener_id, event_type, publication_date, dead_at, completion_attempts,
                               requeued_count, requeued_at
                        FROM event_publication_dead
                        ORDER BY dead_at DESC, id
                        LIMIT :limit OFFSET :offset""")
                .param("limit", page.size())
                .param("offset", page.offset())
                .query((rs, i) -> new DeadLetter(
                        rs.getString("id"),
                        rs.getString("listener_id"),
                        rs.getString("event_type"),
                        utc(rs.getObject("publication_date", LocalDateTime.class)),
                        utc(rs.getObject("dead_at", LocalDateTime.class)),
                        rs.getInt("completion_attempts"),
                        rs.getInt("requeued_count"),
                        utc(rs.getObject("requeued_at", LocalDateTime.class))))
                .list();
        return PageResult.of(items, total, page);
    }

    /**
     * 重投：条件更新占住死信行（requeued_at 为空才能重投，重投次数 + 1），再把登记放回 EVENT_PUBLICATION（状态 FAILED、尝试次数 0、
     * 最近补投时间为空，发布时间不变），同一事务。并发重投同一条：行锁排队，后到的条件更新影响 0 行，不会重复插入；登记表主键是第二道保险。
     */
    @Transactional
    public RequeueOutcome requeue(String id) {
        int claimed = jdbc.sql("""
                        UPDATE event_publication_dead
                        SET requeued_at = UTC_TIMESTAMP(3), requeued_count = requeued_count + 1
                        WHERE id = :id AND requeued_at IS NULL""").param("id", id).update();
        if (claimed == 0) {
            long exists = jdbc.sql("SELECT COUNT(*) FROM event_publication_dead WHERE id = :id")
                    .param("id", id)
                    .query(Long.class)
                    .single();
            return exists == 0 ? RequeueOutcome.NOT_FOUND : RequeueOutcome.ALREADY_REQUEUED;
        }
        jdbc.sql("INSERT INTO EVENT_PUBLICATION (" + COLUMNS + ")"
                        + " SELECT d.id, d.listener_id, d.event_type, d.serialized_event, d.publication_date, NULL,"
                        + " 'FAILED', 0, NULL"
                        + " FROM event_publication_dead d"
                        + " WHERE d.id = :id"
                        + " AND NOT EXISTS (SELECT 1 FROM EVENT_PUBLICATION p WHERE p.id = d.id)")
                .param("id", id)
                .update();
        return RequeueOutcome.REQUEUED;
    }

    /** 待处理的死信条数（已重投的痕迹不算）。 */
    public long countPending() {
        return jdbc.sql("SELECT COUNT(*) FROM event_publication_dead WHERE requeued_at IS NULL")
                .query(Long.class)
                .single();
    }

    /**
     * 删除一批已完成超过 olderThan 的登记（条件与 Spring Modulith 的 deletePublicationsOlderThan 相同，多一个 LIMIT）。
     * 一条语句一个事务，调用方循环到返回值小于 limit。
     */
    public int purgeCompleted(Duration olderThan, int limit) {
        return jdbc.sql("""
                        DELETE FROM EVENT_PUBLICATION
                        WHERE completion_date < NOW(6) - INTERVAL :age SECOND
                          AND (status = 'COMPLETED' OR status IS NULL)
                        LIMIT :limit""")
                .param("age", olderThan.toSeconds())
                .param("limit", limit)
                .update();
    }

    /** 删除一批重投超过 olderThan 的死信痕迹（重投后再次被放弃的 requeued_at 已置空，不会被删）。 */
    public int purgeRequeued(Duration olderThan, int limit) {
        return jdbc.sql("""
                        DELETE FROM event_publication_dead
                        WHERE requeued_at < UTC_TIMESTAMP(3) - INTERVAL :age SECOND
                        LIMIT :limit""")
                .param("age", olderThan.toSeconds())
                .param("limit", limit)
                .update();
    }

    private static Instant utc(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
