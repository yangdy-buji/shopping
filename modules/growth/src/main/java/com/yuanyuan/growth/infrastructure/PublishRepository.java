package com.yuanyuan.growth.infrastructure;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 发布执行的读写（平台 SPI 计划 G3）：认领、回写发布任务的执行状态，回写变体发布结果，账号在聚合发布服务上的授权引用，帖子指标。
 *
 * <p>不插入发布任务（插入只有 {@link PublishQueueWriter}，审核通过才能写）；这里只改已有任务的执行状态。回写一律带认领时的租约（{@code status = RUNNING AND
 * lease_until = 本轮租约}）：租约过期被别的实例重新认领后，旧一轮的回写影响 0 行。
 */
@Repository
public class PublishRepository {

    private final JdbcClient jdbc;

    public PublishRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param status PENDING / RUNNING / POLLING / DONE / FAILED / CANCELLED / MANUAL_DUE / MANUAL_DONE
     * @param providerCode 钉住或已发出的提供方
     * @param externalPostId 提供方的帖子 id
     */
    public record Task(
            long id,
            long variantId,
            long postId,
            Long accountId,
            LocalDateTime dueAt,
            String mode,
            String status,
            int attempt,
            LocalDateTime nextAttemptAt,
            LocalDateTime leaseUntil,
            long approvedBy,
            int postVersion,
            String lastError,
            String providerCode,
            String externalPostId,
            LocalDateTime publishedAt,
            int deferCount,
            LocalDateTime prewarmedAt) {}

    public record Link(
            long accountId,
            String providerCode,
            String accountRef,
            String extHandle,
            String status,
            LocalDateTime linkedAt,
            LocalDateTime checkedAt,
            String lastError) {}

    /** 发布结果（后台显示）。 */
    public record VariantResult(
            long variantId,
            String externalPostId,
            String externalUrl,
            String providerCode,
            LocalDateTime publishedAt,
            String error) {}

    private static final String TASK_COLS =
            "id, variant_id, post_id, account_id, due_at, mode, status, attempt, next_attempt_at,"
                    + " lease_until, approved_by, post_version, last_error, provider_code, external_post_id, published_at, defer_count,"
                    + " prewarmed_at";

    /** 可执行的条件（认领与扫描共用）：到期的自动任务、到点该查状态的异步任务、租约已过期的执行中任务。 */
    private static final String RUNNABLE = "due_at <= ? AND (next_attempt_at IS NULL OR next_attempt_at <= ?) AND ("
            + "(status = 'PENDING' AND mode = 'AUTO') OR status = 'POLLING' OR (status = 'RUNNING' AND lease_until < ?))";

    // ---------------------------------------------------------------- 任务

    public List<Long> runnable(LocalDateTime now, int limit) {
        return jdbc.sql("SELECT id FROM grw_publish_task WHERE " + RUNNABLE + " ORDER BY due_at, id LIMIT ?")
                .params(now, now, now, limit)
                .query(Long.class)
                .list();
    }

    /** 认领：条件更新为 RUNNING 并写租约；影响 1 行才算抢到。 */
    public boolean claim(long id, LocalDateTime now, LocalDateTime lease) {
        return jdbc.sql(
                                "UPDATE grw_publish_task SET status = 'RUNNING', lease_until = ?, updated_at = ? WHERE id = ? AND "
                                        + RUNNABLE)
                        .params(lease, now, id, now, now, now)
                        .update()
                == 1;
    }

    public Optional<Task> find(long id) {
        return jdbc.sql("SELECT " + TASK_COLS + " FROM grw_publish_task WHERE id = ?")
                .param(id)
                .query(Task.class)
                .optional();
    }

    public Optional<Task> findByVariant(long variantId) {
        return jdbc.sql("SELECT " + TASK_COLS + " FROM grw_publish_task WHERE variant_id = ?")
                .param(variantId)
                .query(Task.class)
                .optional();
    }

    /** 每日上限占位：通过上限检查的任务记 published_at（发出前占位，失败或顺延时清空）。 */
    public int reserve(long id, LocalDateTime lease, LocalDateTime at) {
        return jdbc.sql(
                        "UPDATE grw_publish_task SET published_at = ? WHERE id = ? AND status = 'RUNNING' AND lease_until = ?")
                .params(at, id, lease)
                .update();
    }

    /** 某账号在 [from, to) 内已占用的发帖数（执行中占位、处理中、已发出、人工已发）。 */
    public long usedBetween(long accountId, LocalDateTime from, LocalDateTime to) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM grw_publish_task WHERE account_id = ? AND published_at >= ? AND published_at < ?"
                                + " AND status IN ('RUNNING', 'POLLING', 'DONE', 'MANUAL_DONE')")
                .params(accountId, from, to)
                .query(Long.class)
                .single();
    }

    /** 锁住账号行（同一账号的上限检查串行）。 */
    public void lockAccount(long accountId) {
        jdbc.sql("SELECT id FROM grw_account WHERE id = ? FOR UPDATE")
                .param(accountId)
                .query(Long.class)
                .optional();
    }

    public int markDone(
            long id, LocalDateTime lease, String provider, String externalPostId, LocalDateTime at, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_publish_task SET status = 'DONE', provider_code = ?, external_post_id = ?,"
                        + " published_at = COALESCE(published_at, ?), next_attempt_at = NULL, last_error = NULL, updated_at = ?"
                        + " WHERE id = ? AND status = 'RUNNING' AND lease_until = ?")
                .params(provider, externalPostId, at, now, id, lease)
                .update();
    }

    public int markPolling(
            long id,
            LocalDateTime lease,
            String provider,
            String externalPostId,
            LocalDateTime next,
            LocalDateTime now) {
        return jdbc.sql("UPDATE grw_publish_task SET status = 'POLLING', provider_code = ?, external_post_id = ?,"
                        + " published_at = COALESCE(published_at, ?), next_attempt_at = ?, updated_at = ?"
                        + " WHERE id = ? AND status = 'RUNNING' AND lease_until = ?")
                .params(provider, externalPostId, now, next, now, id, lease)
                .update();
    }

    /** 不再重试：FAILED，释放上限占位（没发出去的）。 */
    public int markFailed(
            long id,
            LocalDateTime lease,
            boolean countAttempt,
            String error,
            boolean keepPublishedAt,
            LocalDateTime now) {
        return jdbc.sql("UPDATE grw_publish_task SET status = 'FAILED', attempt = attempt + ?, last_error = ?,"
                        + " published_at = IF(?, published_at, NULL), next_attempt_at = NULL, updated_at = ?"
                        + " WHERE id = ? AND status = 'RUNNING' AND lease_until = ?")
                .params(countAttempt ? 1 : 0, cut(error), keepPublishedAt, now, id, lease)
                .update();
    }

    /** 稍后重试：attempt + 1，钉住提供方（可空 = 下次重新路由），释放上限占位。 */
    public int retryLater(
            long id, LocalDateTime lease, LocalDateTime next, String stickyProvider, String error, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_publish_task SET status = 'PENDING', attempt = attempt + 1, next_attempt_at = ?,"
                        + " provider_code = ?, last_error = ?, published_at = NULL, updated_at = ?"
                        + " WHERE id = ? AND status = 'RUNNING' AND lease_until = ?")
                .params(next, stickyProvider, cut(error), now, id, lease)
                .update();
    }

    /** 处理中的帖子稍后再查（不占重试次数）。 */
    public int pollLater(long id, LocalDateTime lease, LocalDateTime next, String error, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_publish_task SET status = 'POLLING', next_attempt_at = ?, last_error = ?, updated_at = ?"
                                + " WHERE id = ? AND status = 'RUNNING' AND lease_until = ?")
                .params(next, cut(error), now, id, lease)
                .update();
    }

    /** 顺延（不占重试次数）：开关关闭、素材未转存（deferInc = 1）、到每日上限（改到期时间）。 */
    public int defer(
            long id,
            LocalDateTime lease,
            LocalDateTime dueAt,
            LocalDateTime next,
            int deferInc,
            String reason,
            LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_publish_task SET status = 'PENDING', due_at = COALESCE(?, due_at), next_attempt_at = ?,"
                                + " defer_count = defer_count + ?, last_error = ?, published_at = NULL, updated_at = ?"
                                + " WHERE id = ? AND status = 'RUNNING' AND lease_until = ?")
                .params(dueAt, next, deferInc, cut(reason), now, id, lease)
                .update();
    }

    public int cancel(long id, LocalDateTime lease, String reason, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_publish_task SET status = 'CANCELLED', last_error = ?, published_at = NULL, updated_at = ?"
                                + " WHERE id = ? AND status = 'RUNNING' AND lease_until = ?")
                .params(cut(reason), now, id, lease)
                .update();
    }

    /** 到点的人工任务（新账号预热期）：只提醒，不调接口。 */
    public List<Long> manualDue(LocalDateTime now, int limit) {
        return jdbc.sql("SELECT id FROM grw_publish_task WHERE status = 'PENDING' AND mode = 'MANUAL' AND due_at <= ?"
                        + " ORDER BY due_at, id LIMIT ?")
                .params(now, limit)
                .query(Long.class)
                .list();
    }

    public int markManualDue(long id, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_publish_task SET status = 'MANUAL_DUE', updated_at = ?"
                        + " WHERE id = ? AND status = 'PENDING' AND mode = 'MANUAL'")
                .params(now, id)
                .update();
    }

    public int markManualDone(long variantId, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_publish_task SET status = 'MANUAL_DONE', published_at = ?, updated_at = ?"
                        + " WHERE variant_id = ? AND mode = 'MANUAL' AND status IN ('PENDING', 'MANUAL_DUE')")
                .params(now, now, variantId)
                .update();
    }

    /** 到期前 minutes 分钟内、还没预热的自动任务。 */
    public List<Task> toPrewarm(LocalDateTime now, LocalDateTime until, int limit) {
        return jdbc.sql("SELECT " + TASK_COLS + " FROM grw_publish_task WHERE status = 'PENDING' AND mode = 'AUTO'"
                        + " AND prewarmed_at IS NULL AND due_at > ? AND due_at <= ? ORDER BY due_at LIMIT ?")
                .params(now, until, limit)
                .query(Task.class)
                .list();
    }

    public void markPrewarmed(long id, LocalDateTime now) {
        jdbc.sql("UPDATE grw_publish_task SET prewarmed_at = ? WHERE id = ?")
                .params(now, id)
                .update();
    }

    /** 已发出的任务（指标拉取）。 */
    public List<Task> publishedSince(LocalDateTime since, int limit) {
        return jdbc.sql("SELECT " + TASK_COLS
                        + " FROM grw_publish_task WHERE status = 'DONE' AND external_post_id IS NOT NULL"
                        + " AND provider_code IS NOT NULL AND published_at >= ? ORDER BY published_at LIMIT ?")
                .params(since, limit)
                .query(Task.class)
                .list();
    }

    public long countByStatus(String status, LocalDateTime updatedSince) {
        return jdbc.sql("SELECT COUNT(*) FROM grw_publish_task WHERE status = ? AND updated_at >= ?")
                .params(status, updatedSince)
                .query(Long.class)
                .single();
    }

    // ---------------------------------------------------------------- 变体与帖子回写

    public void variantPublished(
            long variantId, String provider, String platformPostId, String url, LocalDateTime at, LocalDateTime now) {
        jdbc.sql("UPDATE grw_post_variant SET publish_status = 'PUBLISHED', provider_code = ?, external_post_id = ?,"
                        + " external_url = ?, published_at = ?, error = NULL, updated_at = ? WHERE id = ?")
                .params(provider, cut128(platformPostId), url, at, now, variantId)
                .update();
    }

    public void variantStatus(long variantId, String publishStatus, String error, LocalDateTime now) {
        jdbc.sql("UPDATE grw_post_variant SET publish_status = ?, error = ?, updated_at = ? WHERE id = ?")
                .params(publishStatus, cut(error), now, variantId)
                .update();
    }

    /**
     * 按任务汇总帖子状态（不动 version：同一帖子其他变体的任务按审核时的版本核对，改 version 会让它们被当成「审核后又改过」）：全部发出 →
     * PUBLISHED；没有待发且有失败 → FAILED；其余保持。
     */
    public void refreshPostStatus(long postId, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE grw_post p SET status = CASE"
                                + " WHEN NOT EXISTS (SELECT 1 FROM grw_publish_task t WHERE t.post_id = p.id"
                                + "   AND t.status NOT IN ('DONE', 'MANUAL_DONE', 'CANCELLED')) THEN 'PUBLISHED'"
                                + " WHEN NOT EXISTS (SELECT 1 FROM grw_publish_task t WHERE t.post_id = p.id"
                                + "   AND t.status IN ('PENDING', 'RUNNING', 'POLLING', 'MANUAL_DUE')) THEN 'FAILED'"
                                + " ELSE p.status END, updated_at = ?"
                                + " WHERE p.id = ? AND p.status IN ('SCHEDULED', 'PUBLISHED', 'FAILED')"
                                + " AND EXISTS (SELECT 1 FROM grw_publish_task t2 WHERE t2.post_id = p.id AND t2.status <> 'CANCELLED')")
                .params(now, postId)
                .update();
    }

    public List<VariantResult> resultsOf(long postId) {
        return jdbc.sql("SELECT id AS variant_id, external_post_id, external_url, provider_code, published_at, error"
                        + " FROM grw_post_variant WHERE post_id = ?")
                .param(postId)
                .query(VariantResult.class)
                .list();
    }

    // ---------------------------------------------------------------- 授权引用

    private static final String LINK_COLS =
            "account_id, provider_code, account_ref, ext_handle, status, linked_at, checked_at, last_error";

    public List<Link> linksOf(long accountId) {
        return jdbc.sql("SELECT " + LINK_COLS + " FROM grw_account_link WHERE account_id = ?")
                .param(accountId)
                .query(Link.class)
                .list();
    }

    public void upsertLink(
            long accountId, String provider, String ref, String handle, String status, LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO grw_account_link (account_id, provider_code, account_ref, ext_handle, status, linked_at, checked_at,"
                                + " version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)"
                                + " ON DUPLICATE KEY UPDATE account_ref = VALUES(account_ref), ext_handle = VALUES(ext_handle),"
                                + " linked_at = IF(status = 'LINKED' AND account_ref = VALUES(account_ref), linked_at, VALUES(linked_at)),"
                                + " status = VALUES(status), checked_at = VALUES(checked_at), last_error = NULL,"
                                + " version = version + 1, updated_at = VALUES(updated_at)")
                .params(accountId, provider, ref, handle, status, now, now, now, now)
                .update();
    }

    public void setLinkStatus(long accountId, String provider, String status, String error, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE grw_account_link SET status = ?, last_error = ?, checked_at = ?, version = version + 1, updated_at = ?"
                                + " WHERE account_id = ? AND provider_code = ?")
                .params(status, cut255(error), now, now, accountId, provider)
                .update();
    }

    // ---------------------------------------------------------------- 指标

    public void upsertMetrics(
            long variantId,
            LocalDate date,
            String provider,
            long impressions,
            long engagements,
            long clicks,
            long saves,
            LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO grw_post_metrics (variant_id, stat_date, provider_code, impressions, engagements, clicks_platform,"
                                + " saves, pulled_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE provider_code = VALUES(provider_code),"
                                + " impressions = VALUES(impressions), engagements = VALUES(engagements),"
                                + " clicks_platform = VALUES(clicks_platform), saves = VALUES(saves), pulled_at = VALUES(pulled_at)")
                .params(variantId, date, provider, impressions, engagements, clicks, saves, now)
                .update();
    }

    private static String cut(String s) {
        return s == null || s.length() <= 500 ? s : s.substring(0, 500);
    }

    private static String cut255(String s) {
        return s == null || s.length() <= 255 ? s : s.substring(0, 255);
    }

    private static String cut128(String s) {
        return s == null || s.length() <= 128 ? s : s.substring(0, 128);
    }
}
