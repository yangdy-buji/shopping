package com.yuanyuan.growth.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 引流表的读写（JdbcClient；只读写 grw_* 表）。时间参数一律 UTC LocalDateTime，JSON 列为 JSON 文本。
 * 发布队列 grw_publish_task 的写入不在这里（{@link PublishQueueWriter}），这里只读任务与撤出（置 CANCELLED）。
 */
@Repository
public class GrowthRepository {

    private final JdbcClient jdbc;

    public GrowthRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 行

    public record AccountRow(
            long id,
            String platform,
            String handle,
            String displayName,
            String providerCode,
            int dailyCap,
            String status,
            LocalDateTime warmupUntil,
            LocalDateTime tokenExpiresAt,
            int version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    public record CampaignRow(
            long id,
            String code,
            String name,
            LocalDateTime startAt,
            LocalDateTime endAt,
            Long couponRuleId,
            BigDecimal budget,
            String currency,
            String status,
            int version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    public record PostRow(
            long id,
            String requestId,
            Long campaignId,
            String topic,
            Long trendTopicId,
            String trendEvidence,
            String productIdsJson,
            String status,
            String source,
            String aiStatus,
            Long aiCallId,
            String title,
            String body,
            String sellingPointsJson,
            String cta,
            String hashtagsJson,
            LocalDateTime scheduledAt,
            String checkResultJson,
            LocalDateTime checkedAt,
            String reviewNote,
            Long submittedBy,
            LocalDateTime submittedAt,
            Long approvedBy,
            LocalDateTime approvedAt,
            long createdBy,
            int version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    public record VariantRow(
            long id,
            long postId,
            String platform,
            Long accountId,
            String text,
            String hashtagsJson,
            String assetIdsJson,
            String overlayText,
            String linkUrl,
            Long shortLinkId,
            String shortUrl,
            String utmContent,
            LocalDateTime scheduledAt,
            String publishMode,
            String publishStatus,
            String violationsJson,
            int version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    public record TaskRow(long variantId, String status, LocalDateTime dueAt, String mode) {}

    // ---------------------------------------------------------------- 账号

    private static final String ACCOUNT_COLS =
            "id, platform, handle, display_name, provider_code, daily_cap, status, warmup_until,"
                    + " token_expires_at, version, created_at, updated_at";

    public void insertAccount(
            long id,
            String platform,
            String handle,
            String displayName,
            int dailyCap,
            String status,
            LocalDateTime warmupUntil,
            long createdBy,
            LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO grw_account (id, platform, handle, display_name, daily_cap, status, warmup_until, created_by,"
                                + " version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)")
                .params(id, platform, handle, displayName, dailyCap, status, warmupUntil, createdBy, now, now)
                .update();
    }

    public int updateAccount(
            long id,
            int expectedVersion,
            String handle,
            String displayName,
            int dailyCap,
            String status,
            LocalDateTime warmupUntil,
            LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_account SET handle = ?, display_name = ?, daily_cap = ?, status = ?, warmup_until = ?,"
                                + " version = version + 1, updated_at = ? WHERE id = ? AND version = ?")
                .params(handle, displayName, dailyCap, status, warmupUntil, now, id, expectedVersion)
                .update();
    }

    public Optional<AccountRow> findAccount(long id) {
        return jdbc.sql("SELECT " + ACCOUNT_COLS + " FROM grw_account WHERE id = ?")
                .param(id)
                .query(AccountRow.class)
                .optional();
    }

    public boolean accountExists(String platform, String handle, long excludeId) {
        return jdbc.sql("SELECT COUNT(*) FROM grw_account WHERE platform = ? AND handle = ? AND id <> ?")
                        .params(platform, handle, excludeId)
                        .query(Long.class)
                        .single()
                > 0;
    }

    public List<AccountRow> listAccounts() {
        return jdbc.sql("SELECT " + ACCOUNT_COLS + " FROM grw_account ORDER BY platform, handle")
                .query(AccountRow.class)
                .list();
    }

    // ---------------------------------------------------------------- 活动

    private static final String CAMPAIGN_COLS =
            "id, code, name, start_at, end_at, coupon_rule_id, budget, currency, status, version, created_at, updated_at";

    public void insertCampaign(
            long id,
            String code,
            String name,
            LocalDateTime startAt,
            LocalDateTime endAt,
            Long couponRuleId,
            BigDecimal budget,
            String currency,
            String status,
            long createdBy,
            LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO grw_campaign (id, code, name, start_at, end_at, coupon_rule_id, budget, currency, status,"
                                + " created_by, version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)")
                .params(id, code, name, startAt, endAt, couponRuleId, budget, currency, status, createdBy, now, now)
                .update();
    }

    public int updateCampaign(
            long id,
            int expectedVersion,
            String name,
            LocalDateTime startAt,
            LocalDateTime endAt,
            Long couponRuleId,
            BigDecimal budget,
            String currency,
            String status,
            LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_campaign SET name = ?, start_at = ?, end_at = ?, coupon_rule_id = ?, budget = ?, currency = ?,"
                                + " status = ?, version = version + 1, updated_at = ? WHERE id = ? AND version = ?")
                .params(name, startAt, endAt, couponRuleId, budget, currency, status, now, id, expectedVersion)
                .update();
    }

    public Optional<CampaignRow> findCampaign(long id) {
        return jdbc.sql("SELECT " + CAMPAIGN_COLS + " FROM grw_campaign WHERE id = ?")
                .param(id)
                .query(CampaignRow.class)
                .optional();
    }

    public boolean campaignCodeExists(String code) {
        return jdbc.sql("SELECT COUNT(*) FROM grw_campaign WHERE code = ?")
                        .param(code)
                        .query(Long.class)
                        .single()
                > 0;
    }

    public List<CampaignRow> listCampaigns() {
        return jdbc.sql("SELECT " + CAMPAIGN_COLS + " FROM grw_campaign ORDER BY id DESC LIMIT 500")
                .query(CampaignRow.class)
                .list();
    }

    // ---------------------------------------------------------------- 帖子

    private static final String POST_COLS = "id, request_id, campaign_id, topic, trend_topic_id, trend_evidence,"
            + " CAST(product_ids AS CHAR) AS product_ids_json, status, source, ai_status, ai_call_id, title, body,"
            + " CAST(selling_points AS CHAR) AS selling_points_json, cta, CAST(hashtags AS CHAR) AS hashtags_json, scheduled_at,"
            + " CAST(check_result AS CHAR) AS check_result_json, checked_at, review_note, submitted_by, submitted_at, approved_by,"
            + " approved_at, created_by, version, created_at, updated_at";

    public void insertPost(PostRow r) {
        jdbc.sql(
                        "INSERT INTO grw_post (id, request_id, campaign_id, topic, trend_topic_id, trend_evidence, product_ids, status,"
                                + " source, ai_status, ai_call_id, title, body, selling_points, cta, hashtags, created_by, version,"
                                + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)")
                .params(
                        r.id(),
                        r.requestId(),
                        r.campaignId(),
                        r.topic(),
                        r.trendTopicId(),
                        r.trendEvidence(),
                        r.productIdsJson(),
                        r.status(),
                        r.source(),
                        r.aiStatus(),
                        r.aiCallId(),
                        r.title(),
                        r.body(),
                        r.sellingPointsJson(),
                        r.cta(),
                        r.hashtagsJson(),
                        r.createdBy(),
                        r.createdAt(),
                        r.updatedAt())
                .update();
    }

    public Optional<PostRow> findPost(long id) {
        return jdbc.sql("SELECT " + POST_COLS + " FROM grw_post WHERE id = ?")
                .param(id)
                .query(PostRow.class)
                .optional();
    }

    public Optional<PostRow> findPostForUpdate(long id) {
        return jdbc.sql("SELECT " + POST_COLS + " FROM grw_post WHERE id = ? FOR UPDATE")
                .param(id)
                .query(PostRow.class)
                .optional();
    }

    public Optional<PostRow> findPostByRequest(String requestId) {
        return jdbc.sql("SELECT " + POST_COLS + " FROM grw_post WHERE request_id = ?")
                .param(requestId)
                .query(PostRow.class)
                .optional();
    }

    public List<PostRow> listPosts(String status, Long campaignId, String keyword, int offset, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + POST_COLS + " FROM grw_post WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        appendFilter(sql, args, status, campaignId, keyword);
        sql.append(" ORDER BY updated_at DESC, id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.sql(sql.toString()).params(args).query(PostRow.class).list();
    }

    public long countPosts(String status, Long campaignId, String keyword) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM grw_post WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        appendFilter(sql, args, status, campaignId, keyword);
        return jdbc.sql(sql.toString()).params(args).query(Long.class).single();
    }

    private static void appendFilter(
            StringBuilder sql, List<Object> args, String status, Long campaignId, String keyword) {
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        if (campaignId != null) {
            sql.append(" AND campaign_id = ?");
            args.add(campaignId);
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append(" AND (topic LIKE ? OR title LIKE ?)");
            String k = "%"
                    + keyword.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            args.add(k);
            args.add(k);
        }
    }

    /** 改创意内容（版本 +1）。 */
    public int updatePostContent(
            long id, int expectedVersion, String title, String body, Long campaignId, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_post SET title = ?, body = ?, campaign_id = ?, version = version + 1, updated_at = ?"
                                + " WHERE id = ? AND version = ?")
                .params(title, body, campaignId, now, id, expectedVersion)
                .update();
    }

    /** 只增版本（变体修改时）。 */
    public int touchPost(long id, int expectedVersion, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET version = version + 1, updated_at = ? WHERE id = ? AND version = ?")
                .params(now, id, expectedVersion)
                .update();
    }

    /** 审核通过后被修改（调用方已锁行）：回到草稿、清审核人，不改版本（发布任务另行撤出）。 */
    public int revertToDraft(long id, String note, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET status = 'DRAFT', approved_by = NULL, approved_at = NULL, review_note = ?,"
                        + " updated_at = ? WHERE id = ? AND status IN ('APPROVED','SCHEDULED','PAUSED','IN_REVIEW')")
                .params(note, now, id)
                .update();
    }

    public void saveCheck(long id, String checkResultJson, LocalDateTime checkedAt) {
        jdbc.sql("UPDATE grw_post SET check_result = ?, checked_at = ? WHERE id = ?")
                .params(checkResultJson, checkedAt, id)
                .update();
    }

    public int markSubmitted(long id, int expectedVersion, LocalDateTime scheduledAt, long by, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_post SET status = 'IN_REVIEW', scheduled_at = ?, submitted_by = ?, submitted_at = ?,"
                                + " review_note = NULL, version = version + 1, updated_at = ? WHERE id = ? AND version = ? AND status = 'DRAFT'")
                .params(scheduledAt, by, now, now, id, expectedVersion)
                .update();
    }

    public int markApproved(long id, int expectedVersion, long by, String note, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_post SET status = 'APPROVED', approved_by = ?, approved_at = ?, review_note = ?,"
                                + " version = version + 1, updated_at = ? WHERE id = ? AND version = ? AND status = 'IN_REVIEW'")
                .params(by, now, note, now, id, expectedVersion)
                .update();
    }

    public int markScheduled(long id, LocalDateTime scheduledAt, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET status = 'SCHEDULED', scheduled_at = ?, updated_at = ?"
                        + " WHERE id = ? AND status IN ('APPROVED','SCHEDULED')")
                .params(scheduledAt, now, id)
                .update();
    }

    public int bumpApproved(long id, int expectedVersion, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET version = version + 1, updated_at = ? WHERE id = ? AND version = ?"
                        + " AND status IN ('APPROVED','SCHEDULED')")
                .params(now, id, expectedVersion)
                .update();
    }

    /** 审核意见（审核中；不改版本，AGW：业务页面「审核通过」先记意见再批准收件箱条目）。 */
    public int saveReviewNote(long id, String note, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET review_note = ?, updated_at = ? WHERE id = ? AND status = 'IN_REVIEW'")
                .params(note, now, id)
                .update();
    }

    /** 重试发布失败的变体（AGW post.variant.retry）：已发布 / 失败的帖子回到排期中。 */
    public int markRescheduledForRetry(long id, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_post SET status = 'SCHEDULED', updated_at = ? WHERE id = ? AND status IN ('PUBLISHED','FAILED')"
                                + " AND approved_by IS NOT NULL")
                .params(now, id)
                .update();
    }

    public int markRejected(long id, int expectedVersion, String note, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET status = 'DRAFT', review_note = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND status = 'IN_REVIEW'")
                .params(note, now, id, expectedVersion)
                .update();
    }

    public int markArchived(long id, int expectedVersion, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET status = 'ARCHIVED', version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND version = ? AND status NOT IN ('PUBLISHED','ARCHIVED')")
                .params(now, id, expectedVersion)
                .update();
    }

    // ---------------------------------------------------------------- 变体

    private static final String VARIANT_COLS =
            "id, post_id, platform, account_id, text, CAST(hashtags AS CHAR) AS hashtags_json,"
                    + " CAST(asset_ids AS CHAR) AS asset_ids_json, overlay_text, link_url, short_link_id, short_url, utm_content, scheduled_at,"
                    + " publish_mode, publish_status, CAST(violations AS CHAR) AS violations_json, version, created_at, updated_at";

    public void insertVariant(VariantRow r) {
        jdbc.sql(
                        "INSERT INTO grw_post_variant (id, post_id, platform, account_id, text, hashtags, asset_ids, overlay_text,"
                                + " link_url, short_link_id, short_url, utm_content, publish_mode, publish_status, violations, version,"
                                + " created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'NONE', ?, 0, ?, ?)")
                .params(
                        r.id(),
                        r.postId(),
                        r.platform(),
                        r.accountId(),
                        r.text(),
                        r.hashtagsJson(),
                        r.assetIdsJson(),
                        r.overlayText(),
                        r.linkUrl(),
                        r.shortLinkId(),
                        r.shortUrl(),
                        r.utmContent(),
                        r.publishMode(),
                        r.violationsJson(),
                        r.createdAt(),
                        r.updatedAt())
                .update();
    }

    public List<VariantRow> variantsOf(long postId) {
        return jdbc.sql("SELECT " + VARIANT_COLS + " FROM grw_post_variant WHERE post_id = ? ORDER BY id")
                .param(postId)
                .query(VariantRow.class)
                .list();
    }

    public List<VariantRow> variantsByIds(List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + VARIANT_COLS + " FROM grw_post_variant WHERE id IN (:ids)")
                .param("ids", ids)
                .query(VariantRow.class)
                .list();
    }

    public void updateVariant(
            long id,
            Long accountId,
            String text,
            String hashtagsJson,
            String assetIdsJson,
            String overlayText,
            LocalDateTime scheduledAt,
            String violationsJson,
            LocalDateTime now) {
        jdbc.sql("UPDATE grw_post_variant SET account_id = ?, text = ?, hashtags = ?, asset_ids = ?, overlay_text = ?,"
                        + " scheduled_at = ?, violations = ?, version = version + 1, updated_at = ? WHERE id = ?")
                .params(accountId, text, hashtagsJson, assetIdsJson, overlayText, scheduledAt, violationsJson, now, id)
                .update();
    }

    public void setVariantPublish(long id, String publishMode, String publishStatus, LocalDateTime now) {
        jdbc.sql("UPDATE grw_post_variant SET publish_mode = ?, publish_status = ?, updated_at = ? WHERE id = ?")
                .params(publishMode, publishStatus, now, id)
                .update();
    }

    public void resetVariantsPublish(long postId, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE grw_post_variant SET publish_status = 'NONE', updated_at = ? WHERE post_id = ? AND publish_status IN ('QUEUED','PAUSED')")
                .params(now, postId)
                .update();
    }

    // ---------------------------------------------------------------- 发布任务（只读与撤出）

    public List<TaskRow> tasksOf(long postId) {
        return jdbc.sql("SELECT variant_id, status, due_at, mode FROM grw_publish_task WHERE post_id = ?")
                .param(postId)
                .query(TaskRow.class)
                .list();
    }

    /** 撤出发布队列：未执行的任务置 CANCELLED（执行中与已完成的不动）。 */
    public int cancelPendingTasks(long postId, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_publish_task SET status = 'CANCELLED', updated_at = ? WHERE post_id = ? AND status = 'PENDING'")
                .params(now, postId)
                .update();
    }

    /** 其他帖子里引用了同一批商品、尚未执行的发布时间（错峰用）。 */
    public List<LocalDateTime> pendingDueTimesForProducts(String productIdsJson, long excludePostId) {
        return jdbc.sql("SELECT t.due_at FROM grw_publish_task t JOIN grw_post p ON p.id = t.post_id"
                        + " WHERE t.status = 'PENDING' AND p.id <> ? AND JSON_OVERLAPS(p.product_ids, CAST(? AS JSON))")
                .params(excludePostId, productIdsJson)
                .query(LocalDateTime.class)
                .list();
    }
}
