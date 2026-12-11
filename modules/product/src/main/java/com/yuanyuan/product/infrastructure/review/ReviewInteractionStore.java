package com.yuanyuan.product.infrastructure.review;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 评价的修改记录、审核记录、举报、有用投票与商家回复（review_revision / moderation / report / helpful_vote / reply）。从 {@link ReviewStore} 拆出（iteration-5 #885）。 */
@Repository
public class ReviewInteractionStore {

    private final JdbcClient jdbc;

    public ReviewInteractionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 行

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
}
