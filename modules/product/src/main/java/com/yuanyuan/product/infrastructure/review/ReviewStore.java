package com.yuanyuan.product.infrastructure.review;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 评价子域持久化（review_* 表，迁移 V202612223301；迭代 5 切片 5B）。只被评价应用服务使用；状态迁移用条件更新（WHERE 当前状态 + version），
 * 影响 0 行由调用方按冲突处理。JSON 列读为文本（CAST AS CHAR）。
 */
@Repository
public class ReviewStore {

    private final JdbcClient jdbc;

    public ReviewStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 行

    public record EligibilityRow(
            long itemId,
            String orderNo,
            long userId,
            long sellerId,
            long productId,
            long familyId,
            long offerId,
            String offerSnapshot,
            String sourceEvent,
            String incentiveSource,
            LocalDateTime eligibleFrom,
            LocalDateTime expiresAt,
            String status,
            LocalDateTime invitedAt) {}

    public record ReviewRow(
            long id,
            Long parentId,
            int seq,
            long itemId,
            long userId,
            long sellerId,
            long productId,
            long offerId,
            String offerSnapshot,
            Integer rating,
            String content,
            int hasMedia,
            long familyId,
            int incentivized,
            String authorRelation,
            String authorName,
            String status,
            String rejectReason,
            int helpfulCount,
            int version,
            LocalDateTime createdAt,
            LocalDateTime publishedAt,
            LocalDateTime updatedAt) {}

    public record MediaRow(
            long id, long reviewId, String objectKey, String url, String status, int sort, LocalDateTime createdAt) {}

    public record ReplyRow(long reviewId, long sellerId, String content, String status, LocalDateTime updatedAt) {}

    public record RevisionRow(Integer rating, String content, long itemId, LocalDateTime createdAt) {}

    public record ModerationRow(
            String stage,
            String result,
            String ruleCodes,
            String reasonCode,
            Long operatorId,
            LocalDateTime createdAt) {}

    public record ReportRow(String reason, String status, LocalDateTime createdAt) {}

    public record StatRow(
            long familyId,
            int reviewCount,
            int ratingSum,
            int star1,
            int star2,
            int star3,
            int star4,
            int star5,
            int mediaCount) {}

    private static final String REVIEW_COLS = """
            r.id, r.parent_id, r.seq, r.item_id, r.user_id, r.seller_id, r.product_id, r.offer_id,
            CAST(r.offer_snapshot AS CHAR) AS offer_snapshot, r.rating, r.content, r.has_media, r.family_id, r.incentivized,
            r.author_relation, r.author_name, r.status, r.reject_reason, r.helpful_count, r.version, r.created_at, r.published_at,
            r.updated_at""";

    private static final String ELIG_COLS = """
            item_id, order_no, user_id, seller_id, product_id, family_id, offer_id, CAST(offer_snapshot AS CHAR) AS offer_snapshot,
            source_event, incentive_source, eligible_from, expires_at, status, invited_at""";

    // ---------------------------------------------------------------- 资格

    /** 撤销首次核销后收回资格：只删未评价的（变更 iteration-5 #325）。 */
    public int deleteOpenEligibility(long itemId, String sourceEvent) {
        return jdbc.sql(
                        "DELETE FROM review_eligibility WHERE item_id = :id AND status = 'OPEN' AND source_event = :src")
                .param("id", itemId)
                .param("src", sourceEvent)
                .update();
    }

    /** 已存在（同一订单行）返回 false。 */
    public boolean insertEligibility(EligibilityRow e, LocalDateTime now) {
        try {
            return jdbc.sql("""
                            INSERT INTO review_eligibility (item_id, order_no, user_id, seller_id, product_id, family_id, offer_id,
                              offer_snapshot, source_event, incentive_source, eligible_from, expires_at, status, created_at, updated_at)
                            VALUES (:item, :order, :user, :seller, :product, :family, :offer, :snap, :src, :inc, :from, :exp, 'OPEN',
                              :now, :now)""")
                            .param("item", e.itemId())
                            .param("order", e.orderNo())
                            .param("user", e.userId())
                            .param("seller", e.sellerId())
                            .param("product", e.productId())
                            .param("family", e.familyId())
                            .param("offer", e.offerId())
                            .param("snap", e.offerSnapshot())
                            .param("src", e.sourceEvent())
                            .param("inc", e.incentiveSource())
                            .param("from", e.eligibleFrom())
                            .param("exp", e.expiresAt())
                            .param("now", now)
                            .update()
                    > 0;
        } catch (DuplicateKeyException dup) {
            return false;
        }
    }

    public Optional<EligibilityRow> eligibility(long itemId, boolean forUpdate) {
        return jdbc.sql("SELECT " + ELIG_COLS + " FROM review_eligibility WHERE item_id = :id"
                        + (forUpdate ? " FOR UPDATE" : ""))
                .param("id", itemId)
                .query(EligibilityRow.class)
                .optional();
    }

    public List<EligibilityRow> eligibilitiesOf(long userId, LocalDateTime now) {
        return jdbc.sql("SELECT " + ELIG_COLS
                        + " FROM review_eligibility WHERE user_id = :u AND status <> 'EXPIRED' AND expires_at > :now"
                        + " ORDER BY eligible_from DESC LIMIT 200")
                .param("u", userId)
                .param("now", now)
                .query(EligibilityRow.class)
                .list();
    }

    public void setEligibilityStatus(long itemId, String status, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE review_eligibility SET status = :s, updated_at = :now WHERE item_id = :id AND status <> 'EXPIRED'")
                .param("s", status)
                .param("now", now)
                .param("id", itemId)
                .update();
    }

    public int expireEligibilities(LocalDateTime now, int limit) {
        return jdbc.sql("""
                        UPDATE review_eligibility SET status = 'EXPIRED', updated_at = :now
                         WHERE status IN ('OPEN', 'REVIEWED') AND expires_at <= :now LIMIT :lim""").param("now", now).param("lim", limit).update();
    }

    /** 留存清理：过期满 30 天的资格行、处理完满 2 年的举报（data_inventory 口径）。返回删除行数。 */
    public int purgeExpired(LocalDateTime now, int limit) {
        int n = jdbc.sql("DELETE FROM review_eligibility WHERE status = 'EXPIRED' AND expires_at < :cut LIMIT :lim")
                .param("cut", now.minusDays(30))
                .param("lim", limit)
                .update();
        n += jdbc.sql("DELETE FROM review_report WHERE status <> 'OPEN' AND updated_at < :cut LIMIT :lim")
                .param("cut", now.minusYears(2))
                .param("lim", limit)
                .update();
        return n;
    }

    /** 邀评候选：可评价、未邀请、已到邀请时点、未过期（按子单）。 */
    public List<String> inviteDueOrders(LocalDateTime dueBefore, LocalDateTime now, int limit) {
        return jdbc.sql("""
                        SELECT DISTINCT order_no FROM review_eligibility
                         WHERE status = 'OPEN' AND invited_at IS NULL AND eligible_from <= :due AND expires_at > :now
                         LIMIT :lim""")
                .param("due", dueBefore)
                .param("now", now)
                .param("lim", limit)
                .query(String.class)
                .list();
    }

    public List<EligibilityRow> eligibilitiesOfOrder(String orderNo) {
        return jdbc.sql("SELECT " + ELIG_COLS + " FROM review_eligibility WHERE order_no = :o ORDER BY item_id")
                .param("o", orderNo)
                .query(EligibilityRow.class)
                .list();
    }

    /** 整单写 invited_at（只写尚未邀请的行，返回影响行数；为 0 表示并发的另一实例已处理）。 */
    public int markInvited(String orderNo, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE review_eligibility SET invited_at = :now, updated_at = :now WHERE order_no = :o AND invited_at IS NULL")
                .param("now", now)
                .param("o", orderNo)
                .update();
    }

    // ---------------------------------------------------------------- 评价

    public Optional<ReviewRow> review(long id, boolean forUpdate) {
        return jdbc.sql("SELECT " + REVIEW_COLS + " FROM review r WHERE r.id = :id" + (forUpdate ? " FOR UPDATE" : ""))
                .param("id", id)
                .query(ReviewRow.class)
                .optional();
    }

    public Optional<ReviewRow> reviewOf(long userId, long familyId, int seq, boolean forUpdate) {
        return jdbc.sql("SELECT " + REVIEW_COLS
                        + " FROM review r WHERE r.user_id = :u AND r.family_id = :f AND r.seq = :s"
                        + (forUpdate ? " FOR UPDATE" : ""))
                .param("u", userId)
                .param("f", familyId)
                .param("s", seq)
                .query(ReviewRow.class)
                .optional();
    }

    public Optional<ReviewRow> followUpOf(long parentId) {
        return jdbc.sql("SELECT " + REVIEW_COLS + " FROM review r WHERE r.parent_id = :p AND r.seq = 1")
                .param("p", parentId)
                .query(ReviewRow.class)
                .optional();
    }

    public void insertReview(ReviewRow r) {
        jdbc.sql("""
                        INSERT INTO review (id, parent_id, seq, item_id, user_id, seller_id, product_id, offer_id, offer_snapshot, rating,
                          content, has_media, family_id, incentivized, author_relation, author_name, status, reject_reason, helpful_count,
                          version, created_at, published_at, updated_at)
                        VALUES (:id, :parent, :seq, :item, :user, :seller, :product, :offer, :snap, :rating, :content, :media, :family,
                          :inc, :rel, :name, :status, NULL, 0, 0, :created, :published, :updated)""")
                .param("id", r.id())
                .param("parent", r.parentId())
                .param("seq", r.seq())
                .param("item", r.itemId())
                .param("user", r.userId())
                .param("seller", r.sellerId())
                .param("product", r.productId())
                .param("offer", r.offerId())
                .param("snap", r.offerSnapshot())
                .param("rating", r.rating())
                .param("content", r.content())
                .param("media", r.hasMedia())
                .param("family", r.familyId())
                .param("inc", r.incentivized())
                .param("rel", r.authorRelation())
                .param("name", r.authorName())
                .param("status", r.status())
                .param("created", r.createdAt())
                .param("published", r.publishedAt())
                .param("updated", r.updatedAt())
                .update();
    }

    /** 更新内容（买家更新或重新提交）；以读到的 version 为条件。 */
    public int updateContent(ReviewRow r, int expectedVersion) {
        return jdbc.sql("""
                        UPDATE review SET item_id = :item, product_id = :product, offer_id = :offer, offer_snapshot = :snap,
                          rating = :rating, content = :content, has_media = :media, incentivized = :inc, author_name = :name,
                          status = :status, reject_reason = NULL, published_at = :published, version = version + 1, updated_at = :updated
                         WHERE id = :id AND version = :v""")
                .param("item", r.itemId())
                .param("product", r.productId())
                .param("offer", r.offerId())
                .param("snap", r.offerSnapshot())
                .param("rating", r.rating())
                .param("content", r.content())
                .param("media", r.hasMedia())
                .param("inc", r.incentivized())
                .param("name", r.authorName())
                .param("status", r.status())
                .param("published", r.publishedAt())
                .param("updated", r.updatedAt())
                .param("id", r.id())
                .param("v", expectedVersion)
                .update();
    }

    public int transition(
            long id,
            String fromStatus,
            String toStatus,
            String rejectReason,
            LocalDateTime publishedAt,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE review SET status = :to, reject_reason = :reason,
                          published_at = COALESCE(published_at, :published), version = version + 1, updated_at = :now
                         WHERE id = :id AND status = :from""")
                .param("to", toStatus)
                .param("reason", rejectReason)
                .param("published", publishedAt)
                .param("now", now)
                .param("id", id)
                .param("from", fromStatus)
                .update();
    }

    public void setHasMedia(long id, boolean hasMedia, LocalDateTime now) {
        jdbc.sql("UPDATE review SET has_media = :m, updated_at = :now WHERE id = :id")
                .param("m", hasMedia ? 1 : 0)
                .param("now", now)
                .param("id", id)
                .update();
    }

    public void setAuthorRelation(long id, String relation, LocalDateTime now) {
        jdbc.sql("UPDATE review SET author_relation = :r, version = version + 1, updated_at = :now WHERE id = :id")
                .param("r", relation)
                .param("now", now)
                .param("id", id)
                .update();
    }

    /** 隐私删除：正文清空、昵称清空、DELETED。 */
    public int anonymize(long id, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE review SET content = '', author_name = '', status = 'DELETED', has_media = 0,
                          version = version + 1, updated_at = :now WHERE id = :id""").param("now", now).param("id", id).update();
    }

    public List<ReviewRow> reviewsOfUser(long userId) {
        return jdbc.sql("SELECT " + REVIEW_COLS + " FROM review r WHERE r.user_id = :u ORDER BY r.created_at DESC")
                .param("u", userId)
                .query(ReviewRow.class)
                .list();
    }

    public long countReviewsOfUser(long userId) {
        return jdbc.sql("SELECT COUNT(*) FROM review WHERE user_id = :u AND status <> 'DELETED'")
                .param("u", userId)
                .query(Long.class)
                .single();
    }

    public List<ReviewRow> pageReviewsOfUser(long userId, long offset, int size) {
        return jdbc.sql("SELECT " + REVIEW_COLS + " FROM review r WHERE r.user_id = :u AND r.status <> 'DELETED'"
                        + " ORDER BY r.created_at DESC, r.id DESC LIMIT :lim OFFSET :off")
                .param("u", userId)
                .param("lim", size)
                .param("off", offset)
                .query(ReviewRow.class)
                .list();
    }

    /** 已发布的主评（款级列表）。不读星级以外的任何“好坏”信号排序：最新 / 最有帮助。 */
    public long countPublished(long familyId, Long productId, Integer star, boolean withMediaOnly) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM review r WHERE ");
        Map<String, Object> p = publishedFilter(sql, familyId, productId, star, withMediaOnly);
        return jdbc.sql(sql.toString()).params(p).query(Long.class).single();
    }

    public List<ReviewRow> pagePublished(
            long familyId,
            Long productId,
            Integer star,
            boolean withMediaOnly,
            boolean mostHelpful,
            long offset,
            int size) {
        StringBuilder sql = new StringBuilder("SELECT " + REVIEW_COLS + " FROM review r WHERE ");
        Map<String, Object> p = publishedFilter(sql, familyId, productId, star, withMediaOnly);
        sql.append(
                mostHelpful
                        ? " ORDER BY r.helpful_count DESC, r.published_at DESC, r.id DESC"
                        : " ORDER BY r.published_at DESC, r.id DESC");
        sql.append(" LIMIT :lim OFFSET :off");
        p.put("lim", size);
        p.put("off", offset);
        return jdbc.sql(sql.toString()).params(p).query(ReviewRow.class).list();
    }

    private static Map<String, Object> publishedFilter(
            StringBuilder sql, long familyId, Long productId, Integer star, boolean withMediaOnly) {
        Map<String, Object> p = new java.util.HashMap<>();
        sql.append("r.family_id = :family AND r.seq = 0 AND r.status = 'PUBLISHED'");
        p.put("family", familyId);
        if (productId != null) {
            sql.append(" AND r.product_id = :product");
            p.put("product", productId);
        }
        if (star != null) {
            sql.append(" AND r.rating = :star");
            p.put("star", star);
        }
        if (withMediaOnly) {
            sql.append(" AND EXISTS (SELECT 1 FROM review_media m WHERE m.review_id = r.id AND m.status = 'APPROVED')");
        }
        return p;
    }

    public List<ReviewRow> publishedFollowUps(List<Long> parentIds) {
        if (parentIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + REVIEW_COLS
                        + " FROM review r WHERE r.parent_id IN (:ids) AND r.seq = 1 AND r.status = 'PUBLISHED'")
                .param("ids", parentIds)
                .query(ReviewRow.class)
                .list();
    }

    /** 运营列表。 */
    public long countAdmin(Long sellerId, String status, Integer star, Boolean replied, Long familyId, Long productId) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM review r WHERE 1 = 1");
        Map<String, Object> p = adminFilter(sql, sellerId, status, star, replied, familyId, productId);
        return jdbc.sql(sql.toString()).params(p).query(Long.class).single();
    }

    public List<ReviewRow> pageAdmin(
            Long sellerId,
            String status,
            Integer star,
            Boolean replied,
            Long familyId,
            Long productId,
            long offset,
            int size) {
        StringBuilder sql = new StringBuilder("SELECT " + REVIEW_COLS + " FROM review r WHERE 1 = 1");
        Map<String, Object> p = adminFilter(sql, sellerId, status, star, replied, familyId, productId);
        sql.append(" ORDER BY r.created_at DESC, r.id DESC LIMIT :lim OFFSET :off");
        p.put("lim", size);
        p.put("off", offset);
        return jdbc.sql(sql.toString()).params(p).query(ReviewRow.class).list();
    }

    private static Map<String, Object> adminFilter(
            StringBuilder sql,
            Long sellerId,
            String status,
            Integer star,
            Boolean replied,
            Long familyId,
            Long productId) {
        Map<String, Object> p = new java.util.HashMap<>();
        if (sellerId != null) {
            sql.append(" AND r.seller_id = :seller");
            p.put("seller", sellerId);
        }
        if (status != null) {
            sql.append(" AND r.status = :status");
            p.put("status", status);
        }
        if (star != null) {
            sql.append(" AND r.rating = :star");
            p.put("star", star);
        }
        if (familyId != null) {
            sql.append(" AND r.family_id = :family");
            p.put("family", familyId);
        }
        if (productId != null) {
            sql.append(" AND r.product_id = :product");
            p.put("product", productId);
        }
        if (replied != null) {
            sql.append(replied ? " AND" : " AND NOT");
            sql.append(" EXISTS (SELECT 1 FROM review_reply y WHERE y.review_id = r.id AND y.status = 'PUBLISHED')");
        }
        return p;
    }

    // ---------------------------------------------------------------- 审核队列

    private static final String QUEUE_WHERE = """
             WHERE r.status <> 'DELETED' AND (r.status = 'PENDING'
                OR EXISTS (SELECT 1 FROM review_media m WHERE m.review_id = r.id AND m.status = 'PENDING')
                OR (r.status = 'PUBLISHED' AND EXISTS (SELECT 1 FROM review_report x WHERE x.review_id = r.id AND x.status = 'OPEN')))""";

    public long countQueue(Long sellerId) {
        return jdbc.sql("SELECT COUNT(*) FROM review r " + QUEUE_WHERE
                        + " AND (:seller IS NULL OR r.seller_id = :seller)")
                .param("seller", sellerId)
                .query(Long.class)
                .single();
    }

    public List<ReviewRow> pageQueue(long offset, int size) {
        return jdbc.sql("SELECT " + REVIEW_COLS + " FROM review r " + QUEUE_WHERE
                        + " ORDER BY r.updated_at, r.id LIMIT :lim OFFSET :off")
                .param("lim", size)
                .param("off", offset)
                .query(ReviewRow.class)
                .list();
    }

    // ---------------------------------------------------------------- 历史、审核记录、举报、投票、回复

    public void insertRevision(long id, long reviewId, Integer rating, String content, long itemId, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO review_revision (id, review_id, rating, content, item_id, created_at)
                        VALUES (:id, :r, :rating, :content, :item, :now)""")
                .param("id", id)
                .param("r", reviewId)
                .param("rating", rating)
                .param("content", content)
                .param("item", itemId)
                .param("now", now)
                .update();
    }

    public List<RevisionRow> revisions(long reviewId) {
        return jdbc.sql(
                        "SELECT rating, content, item_id, created_at FROM review_revision WHERE review_id = :r ORDER BY created_at DESC, id DESC")
                .param("r", reviewId)
                .query(RevisionRow.class)
                .list();
    }

    /** 有编辑历史的评价 id（列表页一次查一页，全局 review，变更 iteration-5 #856）。 */
    public Set<Long> revisedIds(List<Long> reviewIds) {
        if (reviewIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("SELECT DISTINCT review_id FROM review_revision WHERE review_id IN (:ids)")
                .param("ids", reviewIds)
                .query(Long.class)
                .list());
    }

    public int deleteRevisions(long reviewId) {
        return jdbc.sql("DELETE FROM review_revision WHERE review_id = :r")
                .param("r", reviewId)
                .update();
    }

    public void insertModeration(
            long id,
            long reviewId,
            String stage,
            String result,
            String ruleCodesJson,
            String ruleVersion,
            String reasonCode,
            Long operatorId,
            LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO review_moderation (id, review_id, stage, result, rule_codes, rule_version, reason_code, operator_id,
                          created_at) VALUES (:id, :r, :stage, :result, :codes, :ver, :reason, :op, :now)""")
                .param("id", id)
                .param("r", reviewId)
                .param("stage", stage)
                .param("result", result)
                .param("codes", ruleCodesJson)
                .param("ver", ruleVersion)
                .param("reason", reasonCode)
                .param("op", operatorId)
                .param("now", now)
                .update();
    }

    public List<ModerationRow> moderations(long reviewId) {
        return jdbc.sql("""
                        SELECT stage, result, CAST(rule_codes AS CHAR) AS rule_codes, reason_code, operator_id, created_at
                          FROM review_moderation WHERE review_id = :r ORDER BY created_at DESC, id DESC""").param("r", reviewId).query(ModerationRow.class).list();
    }

    public Optional<String> latestAutoRuleCodes(long reviewId) {
        return jdbc.sql("""
                        SELECT CAST(rule_codes AS CHAR) FROM review_moderation WHERE review_id = :r AND stage = 'AUTO'
                         ORDER BY created_at DESC, id DESC LIMIT 1""").param("r", reviewId).query(String.class).optional();
    }

    public boolean insertReport(long id, long reviewId, long reporterId, String reason, LocalDateTime now) {
        try {
            return jdbc.sql("""
                            INSERT INTO review_report (id, review_id, reporter_id, reason, status, created_at, updated_at)
                            VALUES (:id, :r, :u, :reason, 'OPEN', :now, :now)""")
                            .param("id", id)
                            .param("r", reviewId)
                            .param("u", reporterId)
                            .param("reason", reason)
                            .param("now", now)
                            .update()
                    > 0;
        } catch (DuplicateKeyException dup) {
            return false;
        }
    }

    public int countOpenReports(long reviewId) {
        return jdbc.sql("SELECT COUNT(*) FROM review_report WHERE review_id = :r AND status = 'OPEN'")
                .param("r", reviewId)
                .query(Integer.class)
                .single();
    }

    public List<ReportRow> reports(long reviewId) {
        return jdbc.sql(
                        "SELECT reason, status, created_at FROM review_report WHERE review_id = :r ORDER BY created_at DESC")
                .param("r", reviewId)
                .query(ReportRow.class)
                .list();
    }

    public int closeReports(long reviewId, String status, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE review_report SET status = :s, updated_at = :now WHERE review_id = :r AND status = 'OPEN'")
                .param("s", status)
                .param("now", now)
                .param("r", reviewId)
                .update();
    }

    public int deleteReportsBy(long reporterId) {
        return jdbc.sql("DELETE FROM review_report WHERE reporter_id = :u")
                .param("u", reporterId)
                .update();
    }

    /** 首次投票返回 true（并累加 helpful_count）。 */
    public boolean vote(long reviewId, long userId, LocalDateTime now) {
        try {
            jdbc.sql("INSERT INTO review_helpful_vote (review_id, user_id, created_at) VALUES (:r, :u, :now)")
                    .param("r", reviewId)
                    .param("u", userId)
                    .param("now", now)
                    .update();
        } catch (DuplicateKeyException dup) {
            return false;
        }
        jdbc.sql("UPDATE review SET helpful_count = helpful_count + 1 WHERE id = :r")
                .param("r", reviewId)
                .update();
        return true;
    }

    /** 隐私删除投票：被投评价的计数同步减回。 */
    public int deleteVotesBy(long userId) {
        jdbc.sql("""
                        UPDATE review r JOIN review_helpful_vote v ON v.review_id = r.id
                           SET r.helpful_count = GREATEST(r.helpful_count - 1, 0) WHERE v.user_id = :u""").param("u", userId).update();
        return jdbc.sql("DELETE FROM review_helpful_vote WHERE user_id = :u")
                .param("u", userId)
                .update();
    }

    public void upsertReply(long id, long reviewId, long sellerId, long operatorId, String content, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO review_reply (id, review_id, seller_id, operator_id, content, status, created_at, updated_at)
                        VALUES (:id, :r, :seller, :op, :content, 'PUBLISHED', :now, :now)
                        ON DUPLICATE KEY UPDATE operator_id = VALUES(operator_id), content = VALUES(content), status = 'PUBLISHED',
                          updated_at = VALUES(updated_at)""")
                .param("id", id)
                .param("r", reviewId)
                .param("seller", sellerId)
                .param("op", operatorId)
                .param("content", content)
                .param("now", now)
                .update();
    }

    public List<ReplyRow> replies(List<Long> reviewIds) {
        if (reviewIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(
                        "SELECT review_id, seller_id, content, status, updated_at FROM review_reply WHERE review_id IN (:ids) AND status = 'PUBLISHED'")
                .param("ids", reviewIds)
                .query(ReplyRow.class)
                .list();
    }

    // ---------------------------------------------------------------- 图片

    public void insertMedia(long id, long reviewId, String objectKey, int sort, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO review_media (id, review_id, object_key, url, type, status, sort, created_at, updated_at)
                        VALUES (:id, :r, :key, NULL, 'IMAGE', 'PENDING', :sort, :now, :now)""")
                .param("id", id)
                .param("r", reviewId)
                .param("key", objectKey)
                .param("sort", sort)
                .param("now", now)
                .update();
    }

    public List<MediaRow> media(long reviewId) {
        return mediaOf(List.of(reviewId));
    }

    public List<MediaRow> mediaOf(List<Long> reviewIds) {
        if (reviewIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT id, review_id, object_key, url, status, sort, created_at FROM review_media
                         WHERE review_id IN (:ids) AND status <> 'DELETED' ORDER BY review_id, sort, id""").param("ids", reviewIds).query(MediaRow.class).list();
    }

    public void setMedia(long id, String status, String url, LocalDateTime now) {
        jdbc.sql("UPDATE review_media SET status = :s, url = :url, updated_at = :now WHERE id = :id")
                .param("s", status)
                .param("url", url)
                .param("now", now)
                .param("id", id)
                .update();
    }

    // ---------------------------------------------------------------- 汇总

    /** 按款从 review 表重算（只计已发布主评；图片数只计已通过），upsert review_stat。调用方在事务里（行锁靠事务保持）。 */
    public StatRow recomputeStat(long familyId, LocalDateTime now) {
        // 先拿这一款汇总行的行锁再重算（变更 iteration-5 #829）：两条评价同时发布时各自的事务看不到对方未提交的评价，
        // 后提交的会用少一条的结果覆盖先提交的。upsert 取行锁到事务结束，后到的等先到的提交后再统计，就能看到它
        jdbc.sql("""
                        INSERT INTO review_stat (family_id, updated_at) VALUES (:f, :now)
                        ON DUPLICATE KEY UPDATE family_id = family_id""").param("f", familyId).param("now", now).update();
        StatRow s = jdbc.sql("""
                        SELECT :f AS family_id, COUNT(*) AS review_count, COALESCE(SUM(rating), 0) AS rating_sum,
                               COALESCE(SUM(rating = 1), 0) AS star1, COALESCE(SUM(rating = 2), 0) AS star2,
                               COALESCE(SUM(rating = 3), 0) AS star3, COALESCE(SUM(rating = 4), 0) AS star4,
                               COALESCE(SUM(rating = 5), 0) AS star5,
                               (SELECT COUNT(*) FROM review_media m JOIN review x ON x.id = m.review_id
                                 WHERE x.family_id = :f AND x.status = 'PUBLISHED' AND m.status = 'APPROVED') AS media_count
                          FROM review WHERE family_id = :f AND seq = 0 AND status = 'PUBLISHED'""").param("f", familyId).query(StatRow.class).single();
        jdbc.sql("""
                        INSERT INTO review_stat (family_id, review_count, rating_sum, star_1, star_2, star_3, star_4, star_5, media_count,
                          updated_at) VALUES (:f, :c, :sum, :s1, :s2, :s3, :s4, :s5, :m, :now)
                        ON DUPLICATE KEY UPDATE review_count = VALUES(review_count), rating_sum = VALUES(rating_sum),
                          star_1 = VALUES(star_1), star_2 = VALUES(star_2), star_3 = VALUES(star_3), star_4 = VALUES(star_4),
                          star_5 = VALUES(star_5), media_count = VALUES(media_count), updated_at = VALUES(updated_at)""")
                .param("f", familyId)
                .param("c", s.reviewCount())
                .param("sum", s.ratingSum())
                .param("s1", s.star1())
                .param("s2", s.star2())
                .param("s3", s.star3())
                .param("s4", s.star4())
                .param("s5", s.star5())
                .param("m", s.mediaCount())
                .param("now", now)
                .update();
        return s;
    }

    public Optional<StatRow> stat(long familyId) {
        return jdbc.sql("""
                        SELECT family_id, review_count, rating_sum, star_1 AS star1, star_2 AS star2, star_3 AS star3, star_4 AS star4,
                               star_5 AS star5, media_count FROM review_stat WHERE family_id = :f""").param("f", familyId).query(StatRow.class).optional();
    }

    public List<StatRow> stats(List<Long> familyIds) {
        if (familyIds.isEmpty()) {
            return List.of();
        }
        return new ArrayList<>(
                jdbc.sql("""
                        SELECT family_id, review_count, rating_sum, star_1 AS star1, star_2 AS star2, star_3 AS star3, star_4 AS star4,
                               star_5 AS star5, media_count FROM review_stat WHERE family_id IN (:ids)""").param("ids", familyIds).query(StatRow.class).list());
    }

    // ---------------------------------------------------------------- 邀评退出、产品查询、隐私

    /** 历史行的隐私删除（退出状态已迁入通知模块，本表不再写入，变更 iteration-5 #157）。 */
    public int deleteOptOut(long userId) {
        return jdbc.sql("DELETE FROM review_invite_optout WHERE user_id = :u")
                .param("u", userId)
                .update();
    }

    public int deleteEligibilities(long userId) {
        return jdbc.sql("DELETE FROM review_eligibility WHERE user_id = :u")
                .param("u", userId)
                .update();
    }

    /** 产品（本模块表）：款、类型、标题、规格、主图。 */
    public record ProductFacts(
            long productId, long familyId, String productType, String title, String variantAttrs, String mainImage) {}

    public List<ProductFacts> products(List<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT id AS product_id, family_id, product_type, title, CAST(variant_attrs AS CHAR) AS variant_attrs, main_image
                          FROM product WHERE id IN (:ids)""").param("ids", productIds).query(ProductFacts.class).list();
    }

    public List<Long> productIdsOfFamily(long familyId) {
        return jdbc.sql("SELECT id FROM product WHERE family_id = :f")
                .param("f", familyId)
                .query(Long.class)
                .list();
    }
}
