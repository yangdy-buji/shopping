package com.yuanyuan.growth.infrastructure;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 平台 SPI 计划 G4 的表读写（JdbcClient；只读写 grw_* 表）：商品不可售暂停（grw_post 的 pause_* 列、撤出未执行的发布任务）、link-in-bio 条目
 * grw_bio_entry、渠道券码 grw_channel_coupon、帖子效果报表的变体与指标查询。时间参数一律 UTC。
 */
@Repository
public class LinkageRepository {

    private final JdbcClient jdbc;

    public LinkageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 暂停与恢复

    public record PauseInfo(String pauseReason, LocalDateTime pausedAt, LocalDateTime resumeSuggestedAt) {}

    /** 引用该商品、处于给定状态的帖子 id。 */
    public List<Long> postsReferencing(long productId, Collection<String> statuses) {
        return jdbc.sql(
                        "SELECT id FROM grw_post WHERE status IN (:st) AND JSON_CONTAINS(product_ids, CAST(:pid AS JSON))"
                                + " ORDER BY id")
                .param("st", statuses)
                .param("pid", String.valueOf(productId))
                .query(Long.class)
                .list();
    }

    /** 调用方已锁帖子行；不改 version（发布任务按审核时的版本核对，G3 #746）。 */
    public int markPaused(long postId, String reason, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_post SET status = 'PAUSED', pause_reason = ?, paused_at = ?, resume_suggested_at = NULL,"
                                + " updated_at = ? WHERE id = ? AND status IN ('APPROVED','SCHEDULED')")
                .params(reason, now, now, postId)
                .update();
    }

    /**
     * 撤出未执行的发布任务（PENDING、到点待人工发 MANUAL_DUE）置 CANCELLED；执行中的 RUNNING 由执行器核对帖子状态后自行取消，已发出的不动。
     */
    public int cancelUnexecutedTasks(long postId, String reason, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_publish_task SET status = 'CANCELLED', last_error = ?, updated_at = ?"
                        + " WHERE post_id = ? AND status IN ('PENDING','MANUAL_DUE')")
                .params(reason, now, postId)
                .update();
    }

    public int pauseVariants(long postId, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post_variant SET publish_status = 'PAUSED', updated_at = ?"
                        + " WHERE post_id = ? AND publish_status IN ('QUEUED','MANUAL_DUE')")
                .params(now, postId)
                .update();
    }

    public int suggestResume(long postId, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET resume_suggested_at = ?, updated_at = ?"
                        + " WHERE id = ? AND status = 'PAUSED' AND resume_suggested_at IS NULL")
                .params(now, now, postId)
                .update();
    }

    /** 商品又不可售：撤回恢复建议。 */
    public int clearResumeSuggestion(long postId, LocalDateTime now) {
        return jdbc.sql("UPDATE grw_post SET resume_suggested_at = NULL, updated_at = ?"
                        + " WHERE id = ? AND status = 'PAUSED' AND resume_suggested_at IS NOT NULL")
                .params(now, postId)
                .update();
    }

    /** 重新排期：PAUSED → APPROVED（审核人保留），随后由审核服务写发布任务。调用方已锁行。 */
    public int markResumed(long postId, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE grw_post SET status = 'APPROVED', pause_reason = NULL, paused_at = NULL,"
                                + " resume_suggested_at = NULL, updated_at = ? WHERE id = ? AND status = 'PAUSED' AND approved_by IS NOT NULL")
                .params(now, postId)
                .update();
    }

    public Optional<PauseInfo> pauseInfo(long postId) {
        return jdbc.sql("SELECT pause_reason, paused_at, resume_suggested_at FROM grw_post WHERE id = ?")
                .param(postId)
                .query(PauseInfo.class)
                .optional();
    }

    public long countResumeSuggested() {
        return jdbc.sql("SELECT COUNT(*) FROM grw_post WHERE status = 'PAUSED' AND resume_suggested_at IS NOT NULL")
                .query(Long.class)
                .single();
    }

    // ---------------------------------------------------------------- link-in-bio

    public record BioRow(
            long id,
            long accountId,
            int position,
            String title,
            Long imageAssetId,
            long shortLinkId,
            String shortUrl,
            Long productId,
            Long variantId,
            String source,
            LocalDateTime startsAt,
            LocalDateTime endsAt,
            String status,
            long createdBy,
            int version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    private static final String BIO_COLS = "id, account_id, position, title, image_asset_id, short_link_id, short_url,"
            + " product_id, variant_id, source, starts_at, ends_at, status, created_by, version, created_at, updated_at";

    /** 自动条目按 variant_id 唯一：重复写入（重发、人工登记）不重复。 */
    public int insertBio(BioRow r) {
        return jdbc.sql("INSERT IGNORE INTO grw_bio_entry (" + BIO_COLS + ")"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)")
                .params(
                        r.id(),
                        r.accountId(),
                        r.position(),
                        r.title(),
                        r.imageAssetId(),
                        r.shortLinkId(),
                        r.shortUrl(),
                        r.productId(),
                        r.variantId(),
                        r.source(),
                        r.startsAt(),
                        r.endsAt(),
                        r.status(),
                        r.createdBy(),
                        r.createdAt(),
                        r.updatedAt())
                .update();
    }

    public Optional<BioRow> findBio(long id) {
        return jdbc.sql("SELECT " + BIO_COLS + " FROM grw_bio_entry WHERE id = ?")
                .param(id)
                .query(BioRow.class)
                .optional();
    }

    public List<BioRow> bioOfAccount(long accountId) {
        return jdbc.sql("SELECT " + BIO_COLS + " FROM grw_bio_entry WHERE account_id = ?"
                        + " ORDER BY position, starts_at DESC, id DESC")
                .param(accountId)
                .query(BioRow.class)
                .list();
    }

    /** 启用且在有效期内的条目（引用商品可售与否由调用方判定）。 */
    public List<BioRow> liveBio(Collection<Long> accountIds, LocalDateTime now, int limit) {
        if (accountIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + BIO_COLS + " FROM grw_bio_entry WHERE account_id IN (:acc) AND status = 'ACTIVE'"
                        + " AND starts_at <= :now AND (ends_at IS NULL OR ends_at > :now)"
                        + " ORDER BY position, starts_at DESC, id DESC LIMIT :lim")
                .param("acc", accountIds)
                .param("now", now)
                .param("lim", limit)
                .query(BioRow.class)
                .list();
    }

    public int updateBio(
            long id,
            int expectedVersion,
            String title,
            int position,
            LocalDateTime startsAt,
            LocalDateTime endsAt,
            String status,
            LocalDateTime now) {
        return jdbc.sql("UPDATE grw_bio_entry SET title = ?, position = ?, starts_at = ?, ends_at = ?, status = ?,"
                        + " version = version + 1, updated_at = ? WHERE id = ? AND version = ?")
                .params(title, position, startsAt, endsAt, status, now, id, expectedVersion)
                .update();
    }

    // ---------------------------------------------------------------- 渠道券码

    public record CouponRow(
            long id,
            long variantId,
            long postId,
            Long campaignId,
            long templateId,
            Long codeId,
            String code,
            String batchNo,
            long createdBy,
            LocalDateTime createdAt) {}

    private static final String COUPON_COLS =
            "id, variant_id, post_id, campaign_id, template_id, code_id, code, batch_no, created_by, created_at";

    /** variant_id 唯一：并发或重复保存只留第一条。 */
    public int insertCoupon(CouponRow r) {
        return jdbc.sql("INSERT IGNORE INTO grw_channel_coupon (" + COUPON_COLS
                        + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        r.id(),
                        r.variantId(),
                        r.postId(),
                        r.campaignId(),
                        r.templateId(),
                        r.codeId(),
                        r.code(),
                        r.batchNo(),
                        r.createdBy(),
                        r.createdAt())
                .update();
    }

    public List<CouponRow> couponsOfPost(long postId) {
        return jdbc.sql("SELECT " + COUPON_COLS + " FROM grw_channel_coupon WHERE post_id = ? ORDER BY variant_id")
                .param(postId)
                .query(CouponRow.class)
                .list();
    }

    public List<CouponRow> couponsOfVariants(Collection<Long> variantIds) {
        if (variantIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COUPON_COLS + " FROM grw_channel_coupon WHERE variant_id IN (:ids)")
                .param("ids", variantIds)
                .query(CouponRow.class)
                .list();
    }

    // ---------------------------------------------------------------- 效果报表

    public record ReportVariant(
            long variantId,
            long postId,
            String platform,
            Long accountId,
            String utmContent,
            String publishStatus,
            LocalDateTime publishedAt,
            String externalUrl,
            String title,
            String topic,
            String postStatus,
            Long campaignId,
            String productIdsJson) {}

    /**
     * 报表的变体：在 [{@code publishedFrom}, {@code publishedBefore}) 内发布的，或 utm_content 在给定集合里的（区间内有流量）；可按活动、平台、
     * 商品过滤。
     */
    public List<ReportVariant> reportVariants(
            LocalDateTime publishedFrom,
            LocalDateTime publishedBefore,
            Collection<String> contents,
            Long campaignId,
            String platform,
            Long productId,
            int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT v.id AS variant_id, v.post_id, v.platform, v.account_id, v.utm_content, v.publish_status, v.published_at,"
                        + " v.external_url, p.title, p.topic, p.status AS post_status, p.campaign_id,"
                        + " CAST(p.product_ids AS CHAR) AS product_ids_json"
                        + " FROM grw_post_variant v JOIN grw_post p ON p.id = v.post_id WHERE ((v.published_at >= :from"
                        + " AND v.published_at < :before)");
        if (!contents.isEmpty()) {
            sql.append(" OR v.utm_content IN (:contents)");
        }
        sql.append(")");
        if (campaignId != null) {
            sql.append(" AND p.campaign_id = :campaign");
        }
        if (platform != null) {
            sql.append(" AND v.platform = :platform");
        }
        if (productId != null) {
            sql.append(" AND JSON_CONTAINS(p.product_ids, CAST(:pid AS JSON))");
        }
        sql.append(" ORDER BY v.post_id DESC, v.id LIMIT :lim");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString())
                .param("from", publishedFrom)
                .param("before", publishedBefore)
                .param("lim", limit);
        if (!contents.isEmpty()) {
            spec = spec.param("contents", contents);
        }
        if (campaignId != null) {
            spec = spec.param("campaign", campaignId);
        }
        if (platform != null) {
            spec = spec.param("platform", platform);
        }
        if (productId != null) {
            spec = spec.param("pid", String.valueOf(productId));
        }
        return spec.query(ReportVariant.class).list();
    }

    public record MetricsRow(
            long variantId, LocalDate statDate, long impressions, long engagements, long clicksPlatform, long saves) {}

    /** 每个变体在 {@code onOrBefore} 及之前最新一天的累计指标。 */
    public List<MetricsRow> latestMetrics(Collection<Long> variantIds, LocalDate onOrBefore) {
        if (variantIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT m.variant_id, m.stat_date, m.impressions, m.engagements, m.clicks_platform, m.saves"
                        + " FROM grw_post_metrics m JOIN (SELECT variant_id, MAX(stat_date) AS d FROM grw_post_metrics"
                        + " WHERE variant_id IN (:ids) AND stat_date <= :day GROUP BY variant_id) x"
                        + " ON x.variant_id = m.variant_id AND x.d = m.stat_date")
                .param("ids", variantIds)
                .param("day", onOrBefore)
                .query(MetricsRow.class)
                .list();
    }
}
