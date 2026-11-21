package com.yuanyuan.selection.infrastructure;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 决策与一键上架（X3）的数据访问：sel_decision、sel_listing、sel_listing_flow。 */
@Repository
public class DecisionRepository {

    private final JdbcClient jdbc;

    public DecisionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 决策

    public record DecisionRow(
            long id,
            long candidateId,
            long topicId,
            LocalDate bizDate,
            String decision,
            String reasonCode,
            String note,
            String aiRecommendation,
            String overridesJson,
            String expectationJson,
            LocalDate watchUntil,
            long decidedBy,
            LocalDateTime decidedAt) {}

    private static DecisionRow decision(ResultSet rs, int i) throws SQLException {
        return new DecisionRow(
                rs.getLong("id"),
                rs.getLong("candidate_id"),
                rs.getLong("topic_id"),
                rs.getObject("biz_date", LocalDate.class),
                rs.getString("decision"),
                rs.getString("reason_code"),
                rs.getString("note"),
                rs.getString("ai_recommendation"),
                rs.getString("overrides"),
                rs.getString("expectation"),
                rs.getObject("watch_until", LocalDate.class),
                rs.getLong("decided_by"),
                rs.getObject("decided_at", LocalDateTime.class));
    }

    public void insertDecision(DecisionRow d) {
        jdbc.sql("""
                        INSERT INTO sel_decision (id, candidate_id, topic_id, biz_date, decision, reason_code, note, ai_recommendation,
                                                  overrides, expectation, watch_until, decided_by, decided_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(
                        d.id(),
                        d.candidateId(),
                        d.topicId(),
                        d.bizDate(),
                        d.decision(),
                        d.reasonCode(),
                        d.note(),
                        d.aiRecommendation(),
                        d.overridesJson(),
                        d.expectationJson(),
                        d.watchUntil(),
                        d.decidedBy(),
                        d.decidedAt())
                .update();
    }

    public Optional<DecisionRow> decision(long id) {
        return jdbc.sql("SELECT * FROM sel_decision WHERE id = ?")
                .param(id)
                .query(DecisionRepository::decision)
                .optional();
    }

    /** 候选最近一次决定。 */
    public Optional<DecisionRow> latestDecision(long candidateId) {
        return jdbc.sql("SELECT * FROM sel_decision WHERE candidate_id = ? ORDER BY decided_at DESC, id DESC LIMIT 1")
                .param(candidateId)
                .query(DecisionRepository::decision)
                .optional();
    }

    /** 加锁读候选最近一次决定（同一候选的决定串行，防同时两个 LIST）。 */
    public void lockCandidate(long candidateId) {
        jdbc.sql("SELECT id FROM sel_candidate WHERE id = ? FOR UPDATE")
                .param(candidateId)
                .query(Long.class)
                .optional();
    }

    /** 某业务日的 LIST 决定数（不含发品被驳回而结束的）。 */
    public int listDecisionsOn(LocalDate bizDate) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM sel_decision d JOIN sel_listing l ON l.decision_id = d.id
                         WHERE d.biz_date = ? AND d.decision = 'LIST' AND l.status <> 'ABORTED'""").param(bizDate).query(Integer.class).single();
    }

    /**
     * 现在不该出现在今日推荐里的候选：上架中或已上架（流程没被驳回结束）、观察期内、驳回后 suppressDays 天内（最近一次决定为准）。
     */
    public List<Long> blockedCandidates(LocalDate today, LocalDate rejectedSince) {
        return jdbc.sql("""
                        SELECT d.candidate_id FROM sel_decision d
                          LEFT JOIN sel_listing l ON l.decision_id = d.id
                         WHERE d.id = (SELECT d2.id FROM sel_decision d2 WHERE d2.candidate_id = d.candidate_id
                                        ORDER BY d2.decided_at DESC, d2.id DESC LIMIT 1)
                           AND ((d.decision = 'LIST' AND (l.status IS NULL OR l.status <> 'ABORTED'))
                             OR (d.decision = 'WATCH' AND d.watch_until > ?)
                             OR (d.decision = 'REJECT' AND d.biz_date >= ?))""").params(today, rejectedSince).query(Long.class).list();
    }

    // ---------------------------------------------------------------- 上架实例

    public record ListingRow(
            long id,
            long decisionId,
            long candidateId,
            long supplierId,
            String extProductId,
            String extVariantId,
            String contentJson,
            BigDecimal price,
            int stockCap,
            String status,
            String currentStep,
            Long sourceProductId,
            Long sourceVariantId,
            String submissionNo,
            Long productId,
            Long offerId,
            Long bindingId,
            String lastError,
            LocalDateTime nextRetryAt,
            LocalDateTime leaseUntil,
            LocalDateTime listedAt,
            long createdBy,
            int version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt) {}

    private static Long nullableLong(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static ListingRow listing(ResultSet rs, int i) throws SQLException {
        return new ListingRow(
                rs.getLong("id"),
                rs.getLong("decision_id"),
                rs.getLong("candidate_id"),
                rs.getLong("supplier_id"),
                rs.getString("ext_product_id"),
                rs.getString("ext_variant_id"),
                rs.getString("content"),
                rs.getBigDecimal("price"),
                rs.getInt("stock_cap"),
                rs.getString("status"),
                rs.getString("current_step"),
                nullableLong(rs, "source_product_id"),
                nullableLong(rs, "source_variant_id"),
                rs.getString("submission_no"),
                nullableLong(rs, "product_id"),
                nullableLong(rs, "offer_id"),
                nullableLong(rs, "binding_id"),
                rs.getString("last_error"),
                rs.getObject("next_retry_at", LocalDateTime.class),
                rs.getObject("lease_until", LocalDateTime.class),
                rs.getObject("listed_at", LocalDateTime.class),
                rs.getLong("created_by"),
                rs.getInt("version"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class));
    }

    public void insertListing(
            long id,
            long decisionId,
            long candidateId,
            long supplierId,
            String extProductId,
            String extVariantId,
            String contentJson,
            BigDecimal price,
            int stockCap,
            String firstStep,
            long createdBy,
            LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO sel_listing (id, decision_id, candidate_id, supplier_id, ext_product_id, ext_variant_id, content,
                                                 currency, price, stock_cap, status, current_step, created_by, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'USD', ?, ?, 'RUNNING', ?, ?, 0, ?, ?)""")
                .params(
                        id,
                        decisionId,
                        candidateId,
                        supplierId,
                        extProductId,
                        extVariantId,
                        contentJson,
                        price,
                        stockCap,
                        firstStep,
                        createdBy,
                        now,
                        now)
                .update();
    }

    public Optional<ListingRow> listing(long decisionId) {
        return jdbc.sql("SELECT * FROM sel_listing WHERE decision_id = ?")
                .param(decisionId)
                .query(DecisionRepository::listing)
                .optional();
    }

    /** 候选最近一个上架实例。 */
    public Optional<ListingRow> latestListing(long candidateId) {
        return jdbc.sql("SELECT * FROM sel_listing WHERE candidate_id = ? ORDER BY created_at DESC, id DESC LIMIT 1")
                .param(candidateId)
                .query(DecisionRepository::listing)
                .optional();
    }

    public List<ListingRow> listings(String status, int limit) {
        if (status == null || status.isBlank()) {
            return jdbc.sql("SELECT * FROM sel_listing ORDER BY created_at DESC, id DESC LIMIT ?")
                    .param(limit)
                    .query(DecisionRepository::listing)
                    .list();
        }
        return jdbc.sql("SELECT * FROM sel_listing WHERE status = ? ORDER BY created_at DESC, id DESC LIMIT ?")
                .params(status, limit)
                .query(DecisionRepository::listing)
                .list();
    }

    /** 到期该自动推进的实例（等待中的轮询、可重试的失败），按到期时间。 */
    public List<Long> dueListings(LocalDateTime now, int limit) {
        return jdbc.sql("""
                        SELECT decision_id FROM sel_listing
                         WHERE status IN ('RUNNING', 'WAITING', 'FAILED') AND next_retry_at IS NOT NULL AND next_retry_at <= ?
                           AND (lease_until IS NULL OR lease_until < ?)
                         ORDER BY next_retry_at, id LIMIT ?""").params(now, now, limit).query(Long.class).list();
    }

    /** 认领执行租约（条件更新 version + 租约过期）：成功返回 true。 */
    public boolean claim(long decisionId, int version, LocalDateTime leaseUntil, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE sel_listing SET lease_until = ?, version = version + 1, updated_at = ?
                         WHERE decision_id = ? AND version = ? AND (lease_until IS NULL OR lease_until < ?)""").params(leaseUntil, now, decisionId, version, now).update() == 1;
    }

    /** 记录各步产出的外部单据 id（只填空值，不覆盖）。 */
    public void recordRefs(
            long decisionId,
            Long sourceProductId,
            Long sourceVariantId,
            String submissionNo,
            Long productId,
            Long offerId,
            Long bindingId,
            LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_listing SET source_product_id = COALESCE(?, source_product_id),
                               source_variant_id = COALESCE(?, source_variant_id), submission_no = COALESCE(?, submission_no),
                               product_id = COALESCE(?, product_id), offer_id = COALESCE(?, offer_id),
                               binding_id = COALESCE(?, binding_id), updated_at = ?
                         WHERE decision_id = ?""")
                .params(sourceProductId, sourceVariantId, submissionNo, productId, offerId, bindingId, now, decisionId)
                .update();
    }

    /** 改上架内容（发品提交被接受之前的人工重进）。 */
    public void updateContent(long decisionId, String contentJson, LocalDateTime now) {
        jdbc.sql("UPDATE sel_listing SET content = ?, updated_at = ? WHERE decision_id = ?")
                .params(contentJson, now, decisionId)
                .update();
    }

    /** 一次执行结束：写状态、当前步骤、错误、下次自动推进时间，释放租约。 */
    public void release(
            long decisionId,
            String status,
            String currentStep,
            String lastError,
            LocalDateTime nextRetryAt,
            LocalDateTime listedAt,
            LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_listing SET status = ?, current_step = ?, last_error = ?, next_retry_at = ?,
                               listed_at = COALESCE(?, listed_at), lease_until = NULL, version = version + 1, updated_at = ?
                         WHERE decision_id = ?""")
                .params(status, currentStep, truncate(lastError), nextRetryAt, listedAt, now, decisionId)
                .update();
    }

    // ---------------------------------------------------------------- 步骤

    public record StepRow(
            long decisionId,
            String step,
            int seq,
            String status,
            int attempt,
            String errorKind,
            String lastError,
            String outputJson,
            LocalDateTime updatedAt) {}

    private static StepRow step(ResultSet rs, int i) throws SQLException {
        return new StepRow(
                rs.getLong("decision_id"),
                rs.getString("step"),
                rs.getInt("seq"),
                rs.getString("status"),
                rs.getInt("attempt"),
                rs.getString("error_kind"),
                rs.getString("last_error"),
                rs.getString("output"),
                rs.getObject("updated_at", LocalDateTime.class));
    }

    /** 新建实例的安全网（AGW）：提交后流程没能启动时，到点由重试任务接手（流程启动后 release 会改写 next_retry_at）。 */
    public void scheduleStart(long decisionId, LocalDateTime at, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE sel_listing SET next_retry_at = ?, updated_at = ? WHERE decision_id = ? AND next_retry_at IS NULL")
                .params(at, now, decisionId)
                .update();
    }

    public void insertSteps(long decisionId, List<String> steps, LocalDateTime now) {
        for (int i = 0; i < steps.size(); i++) {
            jdbc.sql("""
                            INSERT INTO sel_listing_flow (decision_id, step, seq, status, attempt, updated_at)
                            VALUES (?, ?, ?, 'PENDING', 0, ?)""").params(decisionId, steps.get(i), i + 1, now).update();
        }
    }

    public List<StepRow> steps(long decisionId) {
        return jdbc.sql("SELECT * FROM sel_listing_flow WHERE decision_id = ? ORDER BY seq")
                .param(decisionId)
                .query(DecisionRepository::step)
                .list();
    }

    /** 写一步的结果（attempt + 1 只在真正尝试时）。 */
    public void saveStep(
            long decisionId,
            String step,
            String status,
            boolean attempted,
            String errorKind,
            String lastError,
            String outputJson,
            LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_listing_flow SET status = ?, attempt = attempt + ?, error_kind = ?, last_error = ?,
                               output = COALESCE(?, output), updated_at = ?
                         WHERE decision_id = ? AND step = ?""")
                .params(status, attempted ? 1 : 0, errorKind, truncate(lastError), outputJson, now, decisionId, step)
                .update();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 500 ? s : s.substring(0, 500);
    }
}
