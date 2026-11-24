package com.yuanyuan.b2b.infrastructure;

import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.api.PublishTrigger;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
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
            + " request_generation, requested_at, building_at, live_at, fail_reason, latest_at, hook_attempts,"
            + " next_hook_at, waiting_at, rehooked, db_sha256, version, updated_at";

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
            LocalDateTime latestAt,
            int hookAttempts,
            LocalDateTime nextHookAt,
            LocalDateTime waitingAt,
            boolean rehooked,
            String dbSha256,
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

    /** 排队 → 开始构建；记下此刻的变更计数（中断后又有修改的，不受失败退避影响）。 */
    public int start(long id, int version, long generation, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE b2b_publish_run SET building_at = ?, request_generation = ?, version = version + 1,"
                                + " updated_at = ? WHERE id = ? AND status = 'BUILDING' AND building_at IS NULL AND version = ?")
                .params(now, generation, now, id, version)
                .update();
    }

    /**
     * 更新 latest.json 之前的关口：记下快照版本与内容哈希（有内容哈希而 latest_at 为空 = 可能已经写了 latest，恢复时要去桶里核对）；
     * 记录已被判中断（0 行）就不能再动 latest。
     */
    public int beforeLatest(
            long id, int version, String snapshotVersion, String sha256, long generation, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET snapshot_version = ?, content_sha256 = ?,"
                        + " request_generation = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'BUILDING' AND version = ?")
                .params(snapshotVersion, sha256, generation, now, id, version)
                .update();
    }

    /** 回滚记录补上库里内容的哈希（已有的不改）。 */
    public void setDatabaseHash(long id, String dbSha256) {
        jdbc.sql("UPDATE b2b_publish_run SET db_sha256 = ? WHERE id = ? AND db_sha256 IS NULL")
                .params(dbSha256, id)
                .update();
    }

    /** latest.json 已切到本记录的快照；nextHookAt 之后才会（再次）试部署钩子。 */
    public int markLatest(long id, int version, LocalDateTime nextHookAt, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET latest_at = ?, next_hook_at = ?, version = version + 1,"
                        + " updated_at = ? WHERE id = ? AND status = 'BUILDING' AND latest_at IS NULL AND version = ?")
                .params(now, nextHookAt, now, id, version)
                .update();
    }

    /** 部署钩子失败，稍后再试。 */
    public int hookFailed(long id, int version, int attempts, LocalDateTime nextHookAt, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET hook_attempts = ?, next_hook_at = ?, version = version + 1,"
                        + " updated_at = ? WHERE id = ? AND status = 'BUILDING' AND version = ?")
                .params(attempts, nextHookAt, now, id, version)
                .update();
    }

    /** BUILDING → WAITING_LIVE。 */
    public int waitLive(long id, int version, int attempts, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET status = 'WAITING_LIVE', hook_attempts = ?, next_hook_at = NULL,"
                        + " waiting_at = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'BUILDING' AND version = ?")
                .params(attempts, now, now, id, version)
                .update();
    }

    /** BUILDING → SKIPPED；reason 为空 = 内容没变。 */
    public int skip(long id, int version, String sha256, String reason, long generation, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET status = 'SKIPPED', content_sha256 = ?, fail_reason = ?,"
                        + " request_generation = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'BUILDING' AND version = ?")
                .params(sha256, reason, generation, now, id, version)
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

    /** 构建开始早于 cutoff、latest.json 还没切（或没来得及记）的 BUILDING（进程中断留下的）。 */
    public List<RunRow> staleBuilding(LocalDateTime cutoff) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run WHERE status = 'BUILDING' AND building_at < ?"
                        + " AND latest_at IS NULL")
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

    /** 等待上线的、或已记失败（到时限才上线、钩子其实触发了）的 → LIVE。 */
    public int live(long id, int version, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET status = 'LIVE', live_at = ?, fail_reason = NULL,"
                        + " version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status IN ('WAITING_LIVE', 'FAILED') AND version = ?")
                .params(now, now, id, version)
                .update();
    }

    /** 到时限先补触发一次构建，重新计时；只有一次。 */
    public int rehook(long id, int version, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_publish_run SET rehooked = 1, waiting_at = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = 'WAITING_LIVE' AND rehooked = 0 AND version = ?")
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
        return one("WHERE snapshot_version = ? AND latest_at IS NOT NULL ORDER BY id DESC LIMIT 1", snapshotVersion);
    }

    /** 这个快照版本曾经上线过。 */
    public boolean everLive(String snapshotVersion) {
        return one("WHERE snapshot_version = ? AND live_at IS NOT NULL LIMIT 1", snapshotVersion)
                .isPresent();
    }

    public Optional<RunRow> latest() {
        return one("ORDER BY id DESC LIMIT 1");
    }

    /** 最近一条不是回滚的（自动发布的失败退避只看它：回滚被拒或失败不能挡住积压的发布）。 */
    public Optional<RunRow> latestNotRollback() {
        return one("WHERE trigger_type <> 'ROLLBACK' ORDER BY id DESC LIMIT 1");
    }

    /** latest.json 现在指着的那条（不论之后钩子、上线成不成功）。 */
    public Optional<RunRow> latestWritten() {
        return one("WHERE latest_at IS NOT NULL ORDER BY latest_at DESC, id DESC LIMIT 1");
    }

    /** 站点停在的回滚记录；latest.json 指着的不是回滚则为空。 */
    public Optional<RunRow> currentRollback() {
        return latestWritten().filter(r -> r.trigger() == PublishTrigger.ROLLBACK);
    }

    /** 这条回滚之后有过“分不清是不是新修改”的跳过。 */
    public boolean hashUnknownSince(long rollbackId) {
        return one(
                        "WHERE id > ? AND status = 'SKIPPED' AND fail_reason = 'ROLLED_BACK_HASH_UNKNOWN' LIMIT 1",
                        rollbackId)
                .isPresent();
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

    // ---------- 快照涉及的产品 ----------

    /** 并入这条记录的产品（重复的忽略）。 */
    public void addProducts(long runId, Collection<Long> productIds, LocalDateTime now) {
        for (Long p : productIds) {
            jdbc.sql("INSERT IGNORE INTO b2b_publish_run_product (run_id, product_id, created_at) VALUES (?, ?, ?)")
                    .params(runId, p, now)
                    .update();
        }
    }

    public List<Long> productsOfRun(long runId) {
        return jdbc.sql("SELECT product_id FROM b2b_publish_run_product WHERE run_id = ?")
                .param(runId)
                .query(Long.class)
                .list();
    }

    /** 用过这个快照版本、写过 latest 的全部记录的产品并集；空 = 不清楚。 */
    public List<Long> productsOfSnapshot(String snapshotVersion) {
        return jdbc.sql("SELECT DISTINCT p.product_id FROM b2b_publish_run_product p"
                        + " JOIN b2b_publish_run r ON r.id = p.run_id"
                        + " WHERE r.snapshot_version = ? AND r.latest_at IS NOT NULL")
                .param(snapshotVersion)
                .query(Long.class)
                .list();
    }

    /**
     * 站点此刻可能显示的快照：最近确认上线的那条，以及它之后写过 latest.json 的全部（被取代、钩子报错、记了失败的也可能其实构建成功了）；
     * 从没确认上线过的就是全部写过 latest.json 的。
     */
    public List<RunRow> possiblyOnSite() {
        RunRow live = latestLive().orElse(null);
        if (live == null) {
            return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run WHERE latest_at IS NOT NULL")
                    .query(RunRow.class)
                    .list();
        }
        List<RunRow> out = new ArrayList<>(jdbc.sql("SELECT " + COLS
                        + " FROM b2b_publish_run WHERE latest_at IS NOT NULL AND latest_at >= ? AND id <> ?")
                .params(live.latestAt() == null ? live.requestedAt() : live.latestAt(), live.id())
                .query(RunRow.class)
                .list());
        out.add(live);
        return out;
    }

    private Optional<RunRow> one(String tail, Object... params) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_publish_run " + tail)
                .params(List.of(params))
                .query(RunRow.class)
                .optional();
    }
}
