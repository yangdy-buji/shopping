package com.yuanyuan.selection.infrastructure;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 复盘卡片、命中率与月度汇总（平台 SPI 计划 X4；只读写 sel_* 表，V202612229375）。 */
@Repository
public class ReviewRepository {

    private final JdbcClient jdbc;

    public ReviewRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 上架商品

    /**
     * 一个已上架的选品商品（sel_listing × sel_decision）。
     *
     * @param expectationJson 决策时的预期快照（报告的 expectation；没有为空）
     * @param aiRecommendation 决策时 AI 的上架建议（LIST / WATCH / SKIP）
     */
    public record ListedRow(
            long listingId,
            long decisionId,
            long candidateId,
            long topicId,
            LocalDate decisionDate,
            long supplierId,
            long offerId,
            long productId,
            String contentJson,
            LocalDateTime listedAt,
            LocalDateTime delistedAt,
            String status,
            LocalDate oosSince,
            String outcomeLabel,
            String expectationJson,
            String aiRecommendation,
            String decision) {}

    private static final String LISTED_COLS = """
            l.id AS listing_id, l.decision_id, l.candidate_id, d.topic_id, d.biz_date AS decision_date, l.supplier_id, l.offer_id,
            l.product_id, l.content, l.listed_at, l.delisted_at, l.status, l.oos_since, l.outcome_label, d.expectation,
            d.ai_recommendation, d.decision""";

    private static ListedRow listed(ResultSet rs, int i) throws SQLException {
        return new ListedRow(
                rs.getLong("listing_id"),
                rs.getLong("decision_id"),
                rs.getLong("candidate_id"),
                rs.getLong("topic_id"),
                rs.getObject("decision_date", LocalDate.class),
                rs.getLong("supplier_id"),
                rs.getLong("offer_id"),
                rs.getLong("product_id"),
                rs.getString("content"),
                rs.getObject("listed_at", LocalDateTime.class),
                rs.getObject("delisted_at", LocalDateTime.class),
                rs.getString("status"),
                rs.getObject("oos_since", LocalDate.class),
                rs.getString("outcome_label"),
                rs.getString("expectation"),
                rs.getString("ai_recommendation"),
                rs.getString("decision"));
    }

    /** 在架（LISTED、未下架）的选品商品，按上架时间。 */
    public List<ListedRow> activeListings(int limit) {
        return jdbc.sql("SELECT " + LISTED_COLS + """
                         FROM sel_listing l JOIN sel_decision d ON d.id = l.decision_id
                        WHERE l.status = 'LISTED' AND l.delisted_at IS NULL AND l.offer_id IS NOT NULL AND l.product_id IS NOT NULL
                          AND l.listed_at IS NOT NULL
                        ORDER BY l.listed_at, l.id LIMIT ?""")
                .param(limit)
                .query(ReviewRepository::listed)
                .list();
    }

    public Optional<ListedRow> listedById(long listingId) {
        return jdbc.sql("SELECT " + LISTED_COLS
                        + " FROM sel_listing l JOIN sel_decision d ON d.id = l.decision_id WHERE l.id = ?")
                .param(listingId)
                .query(ReviewRepository::listed)
                .optional();
    }

    /** 上架满 30 天、还没有结果的（含之后下架的）。 */
    public List<ListedRow> listingsAwaitingOutcome(LocalDateTime listedBefore, int limit) {
        return jdbc.sql("SELECT " + LISTED_COLS + """
                         FROM sel_listing l JOIN sel_decision d ON d.id = l.decision_id
                        WHERE l.status IN ('LISTED', 'DELISTED') AND l.listed_at IS NOT NULL AND l.listed_at <= ?
                          AND l.outcome_label IS NULL AND l.offer_id IS NOT NULL
                        ORDER BY l.listed_at, l.id LIMIT ?""")
                .params(listedBefore, limit)
                .query(ReviewRepository::listed)
                .list();
    }

    public void setListingOutcome(long listingId, String label, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE sel_listing SET outcome_label = ?, outcome_at = ?, updated_at = ? WHERE id = ? AND outcome_label IS NULL")
                .params(label, now, now, listingId)
                .update();
    }

    public void setOosSince(long listingId, LocalDate since) {
        jdbc.sql("UPDATE sel_listing SET oos_since = ? WHERE id = ?")
                .params(since, listingId)
                .update();
    }

    /** 采纳下架后：实例标为 DELISTED，不再生成卡片。 */
    public void markDelisted(long listingId, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_listing SET status = 'DELISTED', delisted_at = COALESCE(delisted_at, ?), version = version + 1,
                                               updated_at = ? WHERE id = ?""").params(now, now, listingId).update();
    }

    /** 撤销采纳下架（AGW，listing.delist 回滚）：DELISTED → LISTED。 */
    public void markRelisted(long listingId, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_listing SET status = 'LISTED', delisted_at = NULL, version = version + 1, updated_at = ?
                         WHERE id = ? AND status = 'DELISTED'""").params(now, listingId).update();
    }

    // ---------------------------------------------------------------- 卡片

    public record ReviewRow(
            long id,
            long listingId,
            long decisionId,
            long offerId,
            long productId,
            String period,
            int periodDays,
            LocalDateTime windowFrom,
            LocalDateTime windowTo,
            LocalDate bizDate,
            String metricsJson,
            String verdict,
            String aiStatus,
            String aiRecommendation,
            String aiRaw,
            String guardCode,
            String delistConditionsJson,
            String aiOutputJson,
            Long aiRunId,
            String humanAction,
            String actionStatus,
            String actionResultJson,
            String actionNote,
            Long actedBy,
            LocalDateTime actedAt,
            String outcomeLabel,
            int version,
            LocalDateTime createdAt) {}

    private static ReviewRow review(ResultSet rs, int i) throws SQLException {
        return new ReviewRow(
                rs.getLong("id"),
                rs.getLong("listing_id"),
                rs.getLong("decision_id"),
                rs.getLong("offer_id"),
                rs.getLong("product_id"),
                rs.getString("period"),
                rs.getInt("period_days"),
                rs.getObject("window_from", LocalDateTime.class),
                rs.getObject("window_to", LocalDateTime.class),
                rs.getObject("biz_date", LocalDate.class),
                rs.getString("metrics"),
                rs.getString("verdict"),
                rs.getString("ai_status"),
                rs.getString("ai_recommendation"),
                rs.getString("ai_raw"),
                rs.getString("guard_code"),
                rs.getString("delist_conditions"),
                rs.getString("ai_output"),
                (Long) rs.getObject("ai_run_id", Long.class),
                rs.getString("human_action"),
                rs.getString("action_status"),
                rs.getString("action_result"),
                rs.getString("action_note"),
                (Long) rs.getObject("acted_by", Long.class),
                rs.getObject("acted_at", LocalDateTime.class),
                rs.getString("outcome_label"),
                rs.getInt("version"),
                rs.getObject("created_at", LocalDateTime.class));
    }

    public Set<String> periodsOf(long listingId) {
        return new HashSet<>(jdbc.sql("SELECT period FROM sel_review WHERE listing_id = ?")
                .param(listingId)
                .query(String.class)
                .list());
    }

    public Optional<ReviewRow> byPeriod(long listingId, String period) {
        return jdbc.sql("SELECT * FROM sel_review WHERE listing_id = ? AND period = ?")
                .params(listingId, period)
                .query(ReviewRepository::review)
                .optional();
    }

    /** 写一张卡片；同一商品同一周期已有（并发）返回 false。 */
    public boolean insertReview(ReviewRow r, LocalDateTime now) {
        return jdbc.sql("""
                        INSERT IGNORE INTO sel_review (id, listing_id, decision_id, offer_id, product_id, period, period_days, window_from,
                                                       window_to, biz_date, metrics, verdict, ai_status, ai_recommendation, ai_raw, guard_code,
                                                       delist_conditions, ai_output, ai_run_id, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)""")
                        .params(
                                r.id(),
                                r.listingId(),
                                r.decisionId(),
                                r.offerId(),
                                r.productId(),
                                r.period(),
                                r.periodDays(),
                                r.windowFrom(),
                                r.windowTo(),
                                r.bizDate(),
                                r.metricsJson(),
                                r.verdict(),
                                r.aiStatus(),
                                r.aiRecommendation(),
                                r.aiRaw(),
                                r.guardCode(),
                                r.delistConditionsJson(),
                                r.aiOutputJson(),
                                r.aiRunId(),
                                now,
                                now)
                        .update()
                > 0;
    }

    public Optional<ReviewRow> review(long id) {
        return jdbc.sql("SELECT * FROM sel_review WHERE id = ?")
                .param(id)
                .query(ReviewRepository::review)
                .optional();
    }

    /** PENDING：有 AI 建议、未处理；ACTED：已处理；其余全部。按生成时间倒序。 */
    public List<ReviewRow> reviews(String status, int limit) {
        String where = switch (status == null ? "" : status) {
            case "PENDING" -> " WHERE ai_recommendation IS NOT NULL AND human_action IS NULL";
            case "ACTED" -> " WHERE human_action IS NOT NULL";
            default -> "";
        };
        return jdbc.sql("SELECT * FROM sel_review" + where + " ORDER BY created_at DESC, id DESC LIMIT ?")
                .param(limit)
                .query(ReviewRepository::review)
                .list();
    }

    /** 记录采纳 / 不采纳（条件更新：还没处理过且版本一致）；成功返回 true。 */
    public boolean markActed(
            long id,
            int version,
            String humanAction,
            String actionStatus,
            String actionResultJson,
            String note,
            long actedBy,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE sel_review SET human_action = ?, action_status = ?, action_result = ?, action_note = ?, acted_by = ?, acted_at = ?,
                                              version = version + 1, updated_at = ?
                         WHERE id = ? AND version = ? AND human_action IS NULL""")
                        .params(humanAction, actionStatus, actionResultJson, note, actedBy, now, now, id, version)
                        .update()
                > 0;
    }

    /** 采纳后执行失败：卡片仍为未处理，记下失败原因（可再试）。 */
    public void recordActionFailure(long id, String actionResultJson, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_review SET action_status = 'FAILED', action_result = ?, version = version + 1, updated_at = ?
                         WHERE id = ? AND human_action IS NULL""").params(actionResultJson, now, id).update();
    }

    /** 某商品 since 之后已执行的「调整」（改标题 / 主图）次数。 */
    public int adjustmentsSince(long listingId, LocalDateTime since) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM sel_review
                         WHERE listing_id = ? AND human_action = 'ADOPTED' AND ai_recommendation = 'ADJUST' AND action_status = 'DONE'
                           AND acted_at >= ?""").params(listingId, since).query(Integer.class).single();
    }

    /** 同类目（上架内容的 categoryId）其他选品商品同一周期卡片的指标（同类对照）。 */
    public List<String> peerMetrics(long listingId, String categoryId, String period) {
        if (categoryId == null || categoryId.isBlank()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT r.metrics FROM sel_review r JOIN sel_listing l ON l.id = r.listing_id
                         WHERE r.period = ? AND r.listing_id <> ?
                           AND JSON_UNQUOTE(JSON_EXTRACT(l.content, '$.categoryId')) = ?
                         ORDER BY r.created_at DESC LIMIT 50""")
                .params(period, listingId, categoryId)
                .query(String.class)
                .list();
    }

    /** 生成 30 天以上、还没有结果的卡片。 */
    public List<ReviewRow> reviewsAwaitingOutcome(LocalDateTime createdBefore, int limit) {
        return jdbc.sql(
                        "SELECT * FROM sel_review WHERE outcome_label IS NULL AND created_at <= ? ORDER BY created_at, id LIMIT ?")
                .params(createdBefore, limit)
                .query(ReviewRepository::review)
                .list();
    }

    public void setReviewOutcome(long id, String label, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE sel_review SET outcome_label = ?, outcome_at = ?, updated_at = ? WHERE id = ? AND outcome_label IS NULL")
                .params(label, now, now, id)
                .update();
    }

    // ---------------------------------------------------------------- 月度汇总

    /** 上架决策（有 AI 建议）与对应上架实例的结果。 */
    public record DecisionFact(LocalDate bizDate, String aiRecommendation, String decision, String outcomeLabel) {}

    public List<DecisionFact> decisionFacts(LocalDate since) {
        return jdbc.sql("""
                        SELECT d.biz_date, d.ai_recommendation, d.decision, l.outcome_label
                          FROM sel_decision d LEFT JOIN sel_listing l ON l.decision_id = d.id
                         WHERE d.biz_date >= ? AND d.ai_recommendation IS NOT NULL""")
                .param(since)
                .query((rs, i) -> new DecisionFact(
                        rs.getObject("biz_date", LocalDate.class),
                        rs.getString("ai_recommendation"),
                        rs.getString("decision"),
                        rs.getString("outcome_label")))
                .list();
    }

    public record ReviewFact(LocalDate bizDate, String aiRecommendation, String humanAction, String outcomeLabel) {}

    public List<ReviewFact> reviewFacts(LocalDate since) {
        return jdbc.sql("""
                        SELECT biz_date, ai_recommendation, human_action, outcome_label FROM sel_review
                         WHERE biz_date >= ? AND ai_recommendation IS NOT NULL""")
                .param(since)
                .query((rs, i) -> new ReviewFact(
                        rs.getObject("biz_date", LocalDate.class),
                        rs.getString("ai_recommendation"),
                        rs.getString("human_action"),
                        rs.getString("outcome_label")))
                .list();
    }

    public record StatsRow(
            String month,
            String kind,
            String recommendation,
            int total,
            int acted,
            int adopted,
            int aiEvaluated,
            int aiHits,
            int humanEvaluated,
            int humanHits) {}

    /** 整体替换 since 所在月及之后的汇总。 */
    public void replaceStats(String fromMonth, List<StatsRow> rows, LocalDateTime now) {
        jdbc.sql("DELETE FROM sel_ai_stats WHERE month >= ?").param(fromMonth).update();
        for (StatsRow r : rows) {
            jdbc.sql("""
                            INSERT INTO sel_ai_stats (month, kind, recommendation, total, acted, adopted, ai_evaluated, ai_hits, human_evaluated,
                                                      human_hits, updated_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(
                            r.month(),
                            r.kind(),
                            r.recommendation(),
                            r.total(),
                            r.acted(),
                            r.adopted(),
                            r.aiEvaluated(),
                            r.aiHits(),
                            r.humanEvaluated(),
                            r.humanHits(),
                            now)
                    .update();
        }
    }

    public List<StatsRow> stats(String fromMonth) {
        return jdbc.sql("SELECT * FROM sel_ai_stats WHERE month >= ? ORDER BY month DESC, kind, recommendation")
                .param(fromMonth)
                .query((rs, i) -> new StatsRow(
                        rs.getString("month"),
                        rs.getString("kind"),
                        rs.getString("recommendation"),
                        rs.getInt("total"),
                        rs.getInt("acted"),
                        rs.getInt("adopted"),
                        rs.getInt("ai_evaluated"),
                        rs.getInt("ai_hits"),
                        rs.getInt("human_evaluated"),
                        rs.getInt("human_hits")))
                .list();
    }

    // ---------------------------------------------------------------- 来源可信度

    public record SourceOutcome(String sourceCode, int evaluated, int met) {}

    /**
     * 各来源支撑上架的商品（决定当天及之前 7 天主题关联到该来源的信号）中，30 天结果可评估的个数与达到预期的个数（上架决定在 since 之后）。
     */
    public List<SourceOutcome> sourceOutcomes(LocalDate since) {
        return jdbc.sql("""
                        SELECT x.source_code, COUNT(*) AS evaluated, SUM(CASE WHEN x.outcome_label = 'MET' THEN 1 ELSE 0 END) AS met
                          FROM (SELECT DISTINCT s.source_code, l.id, l.outcome_label
                                  FROM sel_listing l
                                  JOIN sel_decision d ON d.id = l.decision_id
                                  JOIN sel_topic_signal ts ON ts.topic_id = d.topic_id
                                                          AND ts.biz_date BETWEEN DATE_SUB(d.biz_date, INTERVAL 7 DAY) AND d.biz_date
                                  JOIN sel_signal s ON s.id = ts.signal_id
                                 WHERE d.biz_date >= ? AND l.outcome_label IN ('MET', 'MISSED')) x
                         GROUP BY x.source_code ORDER BY x.source_code""")
                .param(since)
                .query((rs, i) ->
                        new SourceOutcome(rs.getString("source_code"), rs.getInt("evaluated"), rs.getInt("met")))
                .list();
    }

    public void updateReliability(String sourceCode, BigDecimal reliability, LocalDateTime now) {
        jdbc.sql("UPDATE sel_source_config SET reliability = ?, updated_at = ? WHERE source_code = ?")
                .params(reliability, now, sourceCode)
                .update();
    }
}
