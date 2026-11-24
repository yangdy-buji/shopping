package com.yuanyuan.b2b.infrastructure;

import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.api.PublishTrigger;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * b2b_publish_run。状态变更都带当前状态与 version 的条件更新，影响 0 行 = 已被别处推进（如中断恢复），调用方放弃后续动作。
 * catalog_version 是每条记录自己的唯一标识（run-{id}），快照版本在 snapshot_version。
 */
@Repository
public class PublishRunRepository {

    private static final String COLS = "id, snapshot_version, content_sha256, status, trigger_type, trigger_by,"
            + " request_generation, requested_at, building_at, live_at, fail_reason, version, updated_at";

    public record RunRow(
            long id,
            String snapshotVersion,
            String contentSha256,
            String status,
            String triggerType,
            Long triggerBy,
            Long requestGeneration,
            LocalDateTime requestedAt,
            LocalDateTime buildingAt,
            LocalDateTime liveAt,
            String failReason,
            int version,
            LocalDateTime updatedAt) {

        public PublishRunStatus statusEnum() {
            return PublishRunStatus.valueOf(status);
        }

        public PublishTrigger trigger() {
            return PublishTrigger.valueOf(triggerType);
        }
    }

    private final JdbcClient jdbc;

    public PublishRunRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 建 BUILDING 记录；buildingAt 为空 = 排队。调用方须已锁 b2b_publish_request 行并确认没有 BUILDING 的。 */
    public void insert(
            long id,
            PublishTrigger trigger,
            Long operatorId,
            String snapshotVersion,
            Long generation,
            String reason,
            LocalDateTime buildingAt,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_publish_run (id, catalog_version, status, trigger_type, trigger_by, snapshot_version,"
                        + " request_generation, reason, requested_at, building_at, version, created_at, updated_at)"
                        + " VALUES (?, ?, 'BUILDING', ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)")
                .params(
                        id,
                        "run-" + id,
                        trigger.name(),
                        operatorId,
                        snapshotVersion,
                        generation,
                        reason,
                        now,
                        buildingAt,
                        now,
                        now)
                .update();
    }

    /** 排队或构建中的记录（当前读，调用方已锁 b2b_publish_request 行）。 */
    public Optional<RunRow> building() {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run WHERE status = 'BUILDING' ORDER BY id LIMIT 1"
                        + " FOR UPDATE")
                .query(RunRow.class)
                .optional();
    }

    public Optional<RunRow> find(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run WHERE id = ?")
                .param(id)
                .query(RunRow.class)
                .optional();
    }

    /** 排队 → 开始构建。 */
    public int start(long id, int version, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET building_at = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'BUILDING' AND building_at IS NULL AND version = ?")
                .params(now, now, id, version)
                .update();
    }

    /** 更新 latest.json 之前的关口：记下快照版本；记录已被判中断（0 行）就不能再动 latest。 */
    public int beforeLatest(
            long id, int version, String snapshotVersion, String sha256, long generation, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET snapshot_version = ?, content_sha256 = ?, request_generation = ?,"
                        + " version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'BUILDING' AND version = ?")
                .params(snapshotVersion, sha256, generation, now, id, version)
                .update();
    }

    /** BUILDING → SKIPPED / WAITING_LIVE。 */
    public int finishBuilding(long id, int version, PublishRunStatus status, String sha256, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET status = ?, content_sha256 = ?, version = version + 1,"
                        + " updated_at = ? WHERE id = ? AND status = 'BUILDING' AND version = ?")
                .params(status.name(), sha256, now, id, version)
                .update();
    }

    /** BUILDING → FAILED；generation 为空则保留原值。 */
    public int fail(long id, int version, Long generation, String reason, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET status = 'FAILED', fail_reason = ?,"
                        + " request_generation = COALESCE(?, request_generation), version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'BUILDING' AND version = ?")
                .params(reason, generation, now, id, version)
                .update();
    }

    /** 构建开始早于 cutoff 仍是 BUILDING 的（进程中断留下的）。 */
    public List<RunRow> staleBuilding(LocalDateTime cutoff) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run WHERE status = 'BUILDING' AND building_at < ?")
                .param(cutoff)
                .query(RunRow.class)
                .list();
    }

    public List<RunRow> waitingLive() {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run WHERE status = 'WAITING_LIVE' ORDER BY id")
                .query(RunRow.class)
                .list();
    }

    /** 新的发布出去了：其余等待上线的记 SUPERSEDED。 */
    public int supersedeWaiting(long exceptId, String reason, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET status = 'FAILED', fail_reason = ?, version = version + 1,"
                        + " updated_at = ? WHERE status = 'WAITING_LIVE' AND id <> ?")
                .params(reason, now, exceptId)
                .update();
    }

    public int live(long id, int version, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET status = 'LIVE', live_at = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'WAITING_LIVE' AND version = ?")
                .params(now, now, id, version)
                .update();
    }

    public int notLive(long id, int version, String reason, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET status = 'FAILED', fail_reason = ?, version = version + 1,"
                        + " updated_at = ? WHERE id = ? AND status = 'WAITING_LIVE' AND version = ?")
                .params(reason, now, id, version)
                .update();
    }

    /** 最近一条让站点指向这个快照版本的记录（判断“内容没变且确实发出去了”）。 */
    public Optional<RunRow> latestOfSnapshot(String snapshotVersion) {
        return one("WHERE snapshot_version = ? AND status <> 'BUILDING' ORDER BY id DESC LIMIT 1", snapshotVersion);
    }

    /** 这个快照版本曾经上线过。 */
    public boolean everLive(String snapshotVersion) {
        return one("WHERE snapshot_version = ? AND live_at IS NOT NULL LIMIT 1", snapshotVersion)
                .isPresent();
    }

    public Optional<RunRow> latest() {
        return one("ORDER BY id DESC LIMIT 1");
    }

    /** 最近一条发出去了的（等待上线或已上线）。 */
    public Optional<RunRow> latestPublished() {
        return one("WHERE status IN ('WAITING_LIVE', 'LIVE') ORDER BY id DESC LIMIT 1");
    }

    public Optional<RunRow> latestLive() {
        return one("WHERE live_at IS NOT NULL ORDER BY live_at DESC, id DESC LIMIT 1");
    }

    public Optional<RunRow> current() {
        return one("WHERE status IN ('BUILDING', 'WAITING_LIVE') ORDER BY id DESC LIMIT 1");
    }

    public List<RunRow> page(int limit, long offset) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run ORDER BY id DESC LIMIT ? OFFSET ?")
                .params(limit, offset)
                .query(RunRow.class)
                .list();
    }

    public long count() {
        return jdbc.sql("SELECT COUNT(*) FROM b2b_publish_run")
                .query(Long.class)
                .single();
    }

    private Optional<RunRow> one(String tail, Object... params) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run " + tail)
                .params(List.of(params))
                .query(RunRow.class)
                .optional();
    }
}
