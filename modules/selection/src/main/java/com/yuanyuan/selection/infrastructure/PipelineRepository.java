package com.yuanyuan.selection.infrastructure;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 选品流水线（X2）的数据访问：sel_pipeline_run、sel_topic、sel_topic_signal、sel_candidate、sel_score、sel_ai_run；只读 sel_signal、sel_source_config。 */
@Repository
public class PipelineRepository {

    private final JdbcClient jdbc;

    public PipelineRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 运行与断点

    public record RunRow(
            long id,
            LocalDate bizDate,
            String step,
            String status,
            String clusterMode,
            Long batchId,
            LocalDateTime batchSubmittedAt,
            String scoreVersion,
            int signalCount,
            int topicCount,
            int candidateCount,
            int filteredCount,
            int recommendedCount,
            int reportCount,
            int attempts,
            String lastError,
            LocalDateTime startedAt,
            LocalDateTime finishedAt,
            int version) {}

    private static RunRow run(ResultSet rs, int i) throws SQLException {
        return new RunRow(
                rs.getLong("id"),
                rs.getObject("biz_date", LocalDate.class),
                rs.getString("step"),
                rs.getString("status"),
                rs.getString("cluster_mode"),
                (Long) rs.getObject("batch_id", Long.class),
                rs.getObject("batch_submitted_at", LocalDateTime.class),
                rs.getString("score_version"),
                rs.getInt("signal_count"),
                rs.getInt("topic_count"),
                rs.getInt("candidate_count"),
                rs.getInt("filtered_count"),
                rs.getInt("recommended_count"),
                rs.getInt("report_count"),
                rs.getInt("attempts"),
                rs.getString("last_error"),
                rs.getObject("started_at", LocalDateTime.class),
                rs.getObject("finished_at", LocalDateTime.class),
                rs.getInt("version"));
    }

    public Optional<RunRow> run(LocalDate bizDate) {
        return jdbc.sql("SELECT * FROM sel_pipeline_run WHERE biz_date = ?")
                .param(bizDate)
                .query(PipelineRepository::run)
                .optional();
    }

    public Optional<RunRow> runByBatch(long batchId) {
        return jdbc.sql("SELECT * FROM sel_pipeline_run WHERE batch_id = ?")
                .param(batchId)
                .query(PipelineRepository::run)
                .optional();
    }

    public List<RunRow> runsWaitingForBatch() {
        return jdbc.sql("SELECT * FROM sel_pipeline_run WHERE status = 'WAITING_BATCH' ORDER BY biz_date")
                .query(PipelineRepository::run)
                .list();
    }

    /** 当天第一次：插入一行（已有则不动），返回是否新插入。 */
    public boolean insertRun(long id, LocalDate bizDate, LocalDateTime now) {
        return jdbc.sql("""
                        INSERT IGNORE INTO sel_pipeline_run (id, biz_date, step, status, attempts, started_at, version, updated_at)
                        VALUES (?, ?, 'NORMALIZE', 'RUNNING', 1, ?, 0, ?)""").params(id, bizDate, now, now).update() > 0;
    }

    /**
     * 认领（条件更新 version + 状态）：把状态改为 RUNNING；返回是否认领成功。正在别的实例上执行（RUNNING 且 updated_at 不早于
     * {@code staleBefore}）的不能认领，只有自己刚插入的行或中断超时的 RUNNING 可以（全局 review，变更 iteration-5 #857；
     * 原先只比 version，另一个实例读到同一版本就能接手正在跑的流水线）。
     */
    public boolean claim(
            long id,
            int version,
            boolean newAttempt,
            boolean justInserted,
            LocalDateTime staleBefore,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE sel_pipeline_run SET status = 'RUNNING', attempts = attempts + ?, finished_at = NULL,
                               version = version + 1, updated_at = ?
                         WHERE id = ? AND version = ?
                           AND (status <> 'RUNNING' OR ? OR updated_at < ?)""")
                        .params(newAttempt ? 1 : 0, now, id, version, justInserted, staleBefore)
                        .update()
                > 0;
    }

    /** 写断点（下一步与计数）。 */
    public void checkpoint(long id, String nextStep, String status, Map<String, Object> counts, LocalDateTime now) {
        StringBuilder sql =
                new StringBuilder("UPDATE sel_pipeline_run SET step = :step, status = :status, version = version + 1,"
                        + " updated_at = :now");
        Map<String, Object> params = new HashMap<>(counts);
        for (String k : counts.keySet()) {
            sql.append(", ").append(k).append(" = :").append(k);
        }
        if ("DONE".equals(nextStep) || "FAILED".equals(status) || "SKIPPED".equals(status)) {
            sql.append(", finished_at = :now");
        }
        sql.append(" WHERE id = :id");
        params.put("step", nextStep);
        params.put("status", status);
        params.put("now", now);
        params.put("id", id);
        jdbc.sql(sql.toString()).params(params).update();
    }

    public void markWaitingBatch(long id, long batchId, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_pipeline_run SET status = 'WAITING_BATCH', cluster_mode = 'BATCH', batch_id = ?,
                               batch_submitted_at = ?, version = version + 1, updated_at = ?
                         WHERE id = ?""").params(batchId, now, now, id).update();
    }

    public void fail(long id, String step, String error, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_pipeline_run SET status = 'FAILED', step = ?, last_error = ?, finished_at = ?,
                               version = version + 1, updated_at = ?
                         WHERE id = ?""").params(step, error, now, now, id).update();
    }

    /** 测试与手动重跑：删掉当天的运行与结果（主题、候选跨天复用，不删）。 */
    public void clearDay(LocalDate bizDate) {
        jdbc.sql("DELETE FROM sel_score WHERE biz_date = ?").param(bizDate).update();
        jdbc.sql("DELETE FROM sel_pipeline_run WHERE biz_date = ?")
                .param(bizDate)
                .update();
    }

    // ---------------------------------------------------------------- 信号

    public record SignalRow(
            long id,
            String sourceCode,
            LocalDate bizDate,
            String kind,
            String text,
            String categoryHint,
            String metricType,
            BigDecimal rawValue,
            BigDecimal strength,
            String evidenceJson,
            String productHintJson) {}

    private static SignalRow signal(ResultSet rs, int i) throws SQLException {
        return new SignalRow(
                rs.getLong("id"),
                rs.getString("source_code"),
                rs.getObject("biz_date", LocalDate.class),
                rs.getString("kind"),
                rs.getString("text"),
                rs.getString("category_hint"),
                rs.getString("metric_type"),
                rs.getBigDecimal("raw_value"),
                rs.getBigDecimal("strength"),
                rs.getString("evidence"),
                rs.getString("product_hint"));
    }

    private static final String SIGNAL_COLS =
            "id, source_code, biz_date, kind, text, category_hint, metric_type, raw_value,"
                    + " strength, evidence, product_hint";

    /** 当天的信号（问卷自报来源是渠道层面的弱信号，不参与聚类）；按来源、文本、id 排序（可重复）。 */
    public List<SignalRow> signalsOf(LocalDate bizDate, String excludedCategoryHint) {
        return jdbc.sql("SELECT " + SIGNAL_COLS + " FROM sel_signal WHERE biz_date = ?"
                        + " AND (category_hint IS NULL OR category_hint <> ?) ORDER BY source_code, text, id")
                .params(bizDate, excludedCategoryHint)
                .query(PipelineRepository::signal)
                .list();
    }

    public record RawValue(String sourceCode, String metricType, BigDecimal rawValue) {}

    /** 同来源同指标在 [from, to] 的原始值（归一的分布）。 */
    public List<RawValue> rawValues(LocalDate from, LocalDate to) {
        return jdbc.sql("SELECT source_code, metric_type, raw_value FROM sel_signal WHERE biz_date BETWEEN ? AND ?"
                        + " ORDER BY source_code, metric_type, raw_value")
                .params(from, to)
                .query((rs, i) -> new RawValue(
                        rs.getString("source_code"), rs.getString("metric_type"), rs.getBigDecimal("raw_value")))
                .list();
    }

    public void updateStrengths(Map<Long, BigDecimal> strengths) {
        strengths.forEach((id, s) -> jdbc.sql("UPDATE sel_signal SET strength = ? WHERE id = ?")
                .params(s, id)
                .update());
    }

    public Map<String, BigDecimal> sourceWeights() {
        Map<String, BigDecimal> m = new HashMap<>();
        jdbc.sql("SELECT source_code, weight FROM sel_source_config")
                .query((rs, i) -> Map.entry(rs.getString(1), rs.getBigDecimal(2)))
                .list()
                .forEach(e -> m.put(e.getKey(), e.getValue()));
        return m;
    }

    // ---------------------------------------------------------------- 主题

    public record TopicRow(
            long id,
            String name,
            String displayName,
            Long platformCategoryId,
            String searchTermsJson,
            String sampleDesc,
            LocalDate firstSeen,
            LocalDate lastSeen,
            String status,
            LocalDate suppressedUntil,
            String sourcingStatus,
            LocalDate sourcingDate) {}

    private static TopicRow topic(ResultSet rs, int i) throws SQLException {
        return new TopicRow(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("display_name"),
                (Long) rs.getObject("platform_category_id", Long.class),
                rs.getString("search_terms"),
                rs.getString("sample_desc"),
                rs.getObject("first_seen", LocalDate.class),
                rs.getObject("last_seen", LocalDate.class),
                rs.getString("status"),
                rs.getObject("suppressed_until", LocalDate.class),
                rs.getString("sourcing_status"),
                rs.getObject("sourcing_date", LocalDate.class));
    }

    public Optional<TopicRow> topicByName(String name) {
        return jdbc.sql("SELECT * FROM sel_topic WHERE name = ?")
                .param(name)
                .query(PipelineRepository::topic)
                .optional();
    }

    public Optional<TopicRow> topic(long id) {
        return jdbc.sql("SELECT * FROM sel_topic WHERE id = ?")
                .param(id)
                .query(PipelineRepository::topic)
                .optional();
    }

    public void insertTopic(
            long id,
            String name,
            String displayName,
            Long categoryId,
            String searchTermsJson,
            String sampleDesc,
            LocalDate bizDate,
            LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO sel_topic (id, name, display_name, platform_category_id, search_terms, sample_desc, first_seen,
                                               last_seen, status, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 0, ?, ?)""")
                .params(id, name, displayName, categoryId, searchTermsJson, sampleDesc, bizDate, bizDate, now, now)
                .update();
    }

    /** 同名主题合并：更新最近出现日与 AI 给的描述（类目、搜索词只在新值非空时覆盖）。 */
    public void touchTopic(
            long id, Long categoryId, String searchTermsJson, String sampleDesc, LocalDate bizDate, LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_topic SET last_seen = GREATEST(last_seen, ?), platform_category_id = COALESCE(?, platform_category_id),
                               search_terms = ?, sample_desc = ?, version = version + 1, updated_at = ?
                         WHERE id = ?""")
                .params(bizDate, categoryId, searchTermsJson, sampleDesc, now, id)
                .update();
    }

    /** 驳回后到期的主题恢复 ACTIVE。 */
    public int reactivateExpiredSuppressions(LocalDate today, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE sel_topic SET status = 'ACTIVE', suppressed_until = NULL, version = version + 1, updated_at = ?
                         WHERE status = 'SUPPRESSED' AND suppressed_until IS NOT NULL AND suppressed_until <= ?""").params(now, today).update();
    }

    /** 驳回主题（X3 的驳回调用；X2 测试直接用）：SUPPRESSED 到 until。 */
    public int suppressTopic(long id, LocalDate until, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE sel_topic SET status = 'SUPPRESSED', suppressed_until = ?, version = version + 1, updated_at = ?
                         WHERE id = ?""").params(until, now, id).update();
    }

    public void linkSignal(long topicId, long signalId, LocalDate bizDate) {
        jdbc.sql("INSERT IGNORE INTO sel_topic_signal (topic_id, signal_id, biz_date) VALUES (?, ?, ?)")
                .params(topicId, signalId, bizDate)
                .update();
    }

    public void unlinkDay(LocalDate bizDate) {
        jdbc.sql("DELETE FROM sel_topic_signal WHERE biz_date = ?")
                .param(bizDate)
                .update();
    }

    public int purgeLinks(LocalDate before) {
        return jdbc.sql("DELETE FROM sel_topic_signal WHERE biz_date < ?")
                .param(before)
                .update();
    }

    public void setSourcing(long topicId, String status, LocalDate bizDate, LocalDateTime now) {
        jdbc.sql("UPDATE sel_topic SET sourcing_status = ?, sourcing_date = ?, updated_at = ? WHERE id = ?")
                .params(status, bizDate, now, topicId)
                .update();
    }

    /** 当天有关联信号的主题。 */
    public List<TopicRow> topicsOf(LocalDate bizDate) {
        return jdbc.sql(
                        "SELECT t.* FROM sel_topic t WHERE t.id IN (SELECT topic_id FROM sel_topic_signal WHERE biz_date = ?)"
                                + " ORDER BY t.id")
                .param(bizDate)
                .query(PipelineRepository::topic)
                .list();
    }

    /** 主题在 [from, to] 的关联信号（打分用：强度、来源、日期）。 */
    public List<SignalRow> topicSignals(long topicId, LocalDate from, LocalDate to) {
        return jdbc.sql(
                        "SELECT s.id, s.source_code, s.biz_date, s.kind, s.text, s.category_hint, s.metric_type, s.raw_value,"
                                + " s.strength, s.evidence, s.product_hint FROM sel_topic_signal ts JOIN sel_signal s ON s.id = ts.signal_id"
                                + " WHERE ts.topic_id = ? AND ts.biz_date BETWEEN ? AND ? ORDER BY s.biz_date, s.source_code, s.id")
                .params(topicId, from, to)
                .query(PipelineRepository::signal)
                .list();
    }

    // ---------------------------------------------------------------- 候选

    public record CandidateRow(
            long id,
            long topicId,
            long supplierId,
            String extProductId,
            String extVariantId,
            String title,
            String imageUrl,
            int matchRank,
            BigDecimal sourceCost,
            BigDecimal shippingCost,
            BigDecimal landedCost,
            BigDecimal floorPrice,
            BigDecimal suggestedPrice,
            BigDecimal marginAmount,
            BigDecimal marginRate,
            String costDetailJson,
            String filterResultJson,
            String status,
            LocalDate lastBizDate) {}

    private static CandidateRow candidate(ResultSet rs, int i) throws SQLException {
        return new CandidateRow(
                rs.getLong("id"),
                rs.getLong("topic_id"),
                rs.getLong("supplier_id"),
                rs.getString("ext_product_id"),
                rs.getString("ext_variant_id"),
                rs.getString("title"),
                rs.getString("image_url"),
                rs.getInt("match_rank"),
                rs.getBigDecimal("source_cost"),
                rs.getBigDecimal("shipping_cost"),
                rs.getBigDecimal("landed_cost"),
                rs.getBigDecimal("floor_price"),
                rs.getBigDecimal("suggested_price"),
                rs.getBigDecimal("margin_amount"),
                rs.getBigDecimal("margin_rate"),
                rs.getString("cost_detail"),
                rs.getString("filter_result"),
                rs.getString("status"),
                rs.getObject("last_biz_date", LocalDate.class));
    }

    /** 主题 × 供应商 × 外部商品唯一：已有则更新标题与名次，返回 id。 */
    public long upsertCandidate(
            long newId,
            long topicId,
            long supplierId,
            String extProductId,
            String title,
            int matchRank,
            LocalDate bizDate,
            LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO sel_candidate (id, topic_id, supplier_id, ext_product_id, title, match_rank, currency, status,
                                                   last_biz_date, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, 'USD', 'UNPRICED', ?, 0, ?, ?)
                        ON DUPLICATE KEY UPDATE title = VALUES(title), match_rank = VALUES(match_rank), status = 'UNPRICED',
                               last_biz_date = VALUES(last_biz_date), version = version + 1, updated_at = VALUES(updated_at)""")
                .params(newId, topicId, supplierId, extProductId, title, matchRank, bizDate, now, now)
                .update();
        return jdbc.sql("SELECT id FROM sel_candidate WHERE topic_id = ? AND supplier_id = ? AND ext_product_id = ?")
                .params(topicId, supplierId, extProductId)
                .query(Long.class)
                .single();
    }

    public void updateMeasurement(
            long id,
            String extVariantId,
            String imageUrl,
            BigDecimal sourceCost,
            BigDecimal shippingCost,
            BigDecimal landedCost,
            BigDecimal floorPrice,
            BigDecimal suggestedPrice,
            BigDecimal marginAmount,
            BigDecimal marginRate,
            String costDetailJson,
            String filterResultJson,
            String status,
            LocalDateTime now) {
        jdbc.sql("""
                        UPDATE sel_candidate SET ext_variant_id = ?, image_url = ?, source_cost = ?, shipping_cost = ?, landed_cost = ?,
                               floor_price = ?, suggested_price = ?, margin_amount = ?, margin_rate = ?, cost_detail = ?,
                               filter_result = ?, status = ?, version = version + 1, updated_at = ?
                         WHERE id = ?""")
                .params(
                        extVariantId,
                        imageUrl,
                        sourceCost,
                        shippingCost,
                        landedCost,
                        floorPrice,
                        suggestedPrice,
                        marginAmount,
                        marginRate,
                        costDetailJson,
                        filterResultJson,
                        status,
                        now,
                        id)
                .update();
    }

    /** 重新匹配主题前：把它当天已有的候选标 DROPPED（重跑时名次之外的旧候选不留在当天结果里）。 */
    public void dropTopicCandidates(long topicId, LocalDate bizDate, LocalDateTime now) {
        jdbc.sql("UPDATE sel_candidate SET status = 'DROPPED', updated_at = ? WHERE topic_id = ? AND last_biz_date = ?")
                .params(now, topicId, bizDate)
                .update();
    }

    public Optional<CandidateRow> candidate(long id) {
        return jdbc.sql("SELECT * FROM sel_candidate WHERE id = ?")
                .param(id)
                .query(PipelineRepository::candidate)
                .optional();
    }

    /** 当天评估过的候选（主题 id、名次、id 排序）。 */
    public List<CandidateRow> candidatesOf(LocalDate bizDate) {
        return jdbc.sql("SELECT * FROM sel_candidate WHERE last_biz_date = ? AND status <> 'DROPPED'"
                        + " ORDER BY topic_id, match_rank, id")
                .param(bizDate)
                .query(PipelineRepository::candidate)
                .list();
    }

    // ---------------------------------------------------------------- 分数

    public record ScoreRow(
            long id,
            long candidateId,
            LocalDate bizDate,
            String scoreVersion,
            BigDecimal total,
            BigDecimal weighted,
            BigDecimal confidence,
            int sourceCount,
            String dimensionsJson,
            int rankNo,
            String reportStatus,
            Long aiRunId) {}

    private static ScoreRow score(ResultSet rs, int i) throws SQLException {
        return new ScoreRow(
                rs.getLong("id"),
                rs.getLong("candidate_id"),
                rs.getObject("biz_date", LocalDate.class),
                rs.getString("score_version"),
                rs.getBigDecimal("total"),
                rs.getBigDecimal("weighted"),
                rs.getBigDecimal("confidence"),
                rs.getInt("source_count"),
                rs.getString("dimensions"),
                rs.getInt("rank_no"),
                rs.getString("report_status"),
                (Long) rs.getObject("ai_run_id", Long.class));
    }

    public void deleteScores(LocalDate bizDate) {
        jdbc.sql("DELETE FROM sel_score WHERE biz_date = ?").param(bizDate).update();
    }

    public void insertScore(
            long id,
            long candidateId,
            LocalDate bizDate,
            String scoreVersion,
            BigDecimal total,
            BigDecimal weighted,
            BigDecimal confidence,
            int sourceCount,
            String dimensionsJson,
            int rankNo,
            LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO sel_score (id, candidate_id, biz_date, score_version, total, weighted, confidence, source_count,
                                               dimensions, rank_no, report_status, scored_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'NOT_REQUESTED', ?)""")
                .params(
                        id,
                        candidateId,
                        bizDate,
                        scoreVersion,
                        total,
                        weighted,
                        confidence,
                        sourceCount,
                        dimensionsJson,
                        rankNo,
                        now)
                .update();
    }

    public void updateScoreAfterReport(
            long id, BigDecimal total, BigDecimal weighted, String dimensionsJson, String reportStatus, Long aiRunId) {
        jdbc.sql("""
                        UPDATE sel_score SET total = ?, weighted = ?, dimensions = ?, report_status = ?, ai_run_id = ?
                         WHERE id = ?""")
                .params(total, weighted, dimensionsJson, reportStatus, aiRunId, id)
                .update();
    }

    public void updateRank(long id, int rankNo) {
        jdbc.sql("UPDATE sel_score SET rank_no = ? WHERE id = ?")
                .params(rankNo, id)
                .update();
    }

    /** 当天的分数，名次升序。 */
    public List<ScoreRow> scoresOf(LocalDate bizDate) {
        return jdbc.sql("SELECT * FROM sel_score WHERE biz_date = ? ORDER BY rank_no, candidate_id")
                .param(bizDate)
                .query(PipelineRepository::score)
                .list();
    }

    public Optional<ScoreRow> latestScore(long candidateId) {
        return jdbc.sql("SELECT * FROM sel_score WHERE candidate_id = ? ORDER BY biz_date DESC LIMIT 1")
                .param(candidateId)
                .query(PipelineRepository::score)
                .optional();
    }

    // ---------------------------------------------------------------- AI 产出

    public record AiRunRow(
            long id,
            String refType,
            long refId,
            LocalDate bizDate,
            String purpose,
            String model,
            String promptCode,
            int promptVersion,
            String outcome,
            String outputJson,
            String citationsJson,
            String verificationJson,
            BigDecimal costUsd,
            Long aiCallId,
            LocalDateTime createdAt) {}

    private static AiRunRow aiRun(ResultSet rs, int i) throws SQLException {
        return new AiRunRow(
                rs.getLong("id"),
                rs.getString("ref_type"),
                rs.getLong("ref_id"),
                rs.getObject("biz_date", LocalDate.class),
                rs.getString("purpose"),
                rs.getString("model"),
                rs.getString("prompt_code"),
                rs.getInt("prompt_version"),
                rs.getString("outcome"),
                rs.getString("output"),
                rs.getString("citations"),
                rs.getString("verification"),
                rs.getBigDecimal("cost_usd"),
                (Long) rs.getObject("ai_call_id", Long.class),
                rs.getObject("created_at", LocalDateTime.class));
    }

    public void insertAiRun(
            long id,
            String refType,
            long refId,
            LocalDate bizDate,
            String purpose,
            String model,
            String promptCode,
            int promptVersion,
            String inputHash,
            String outcome,
            String outputJson,
            String citationsJson,
            String verificationJson,
            BigDecimal costUsd,
            Long aiCallId,
            LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO sel_ai_run (id, ref_type, ref_id, biz_date, purpose, model, prompt_code, prompt_version, input_hash,
                                                outcome, output, citations, verification, cost_usd, ai_call_id, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(
                        id,
                        refType,
                        refId,
                        bizDate,
                        purpose,
                        model == null ? "" : model,
                        promptCode,
                        promptVersion,
                        inputHash,
                        outcome,
                        outputJson,
                        citationsJson,
                        verificationJson,
                        costUsd == null ? BigDecimal.ZERO : costUsd,
                        aiCallId,
                        now)
                .update();
    }

    public void updateAiRunVerification(long id, String verificationJson) {
        jdbc.sql("UPDATE sel_ai_run SET verification = ? WHERE id = ?")
                .params(verificationJson, id)
                .update();
    }

    /** 候选在 since（含）之后最近一次成功的分析报告。 */
    public Optional<AiRunRow> latestOkAnalysis(long candidateId, LocalDate since) {
        return jdbc.sql("""
                        SELECT * FROM sel_ai_run WHERE ref_type = 'CANDIDATE' AND ref_id = ? AND purpose = 'selection.analysis'
                           AND outcome = 'OK' AND biz_date >= ? ORDER BY biz_date DESC, id DESC LIMIT 1""")
                .params(candidateId, since)
                .query(PipelineRepository::aiRun)
                .optional();
    }

    public Optional<AiRunRow> aiRun(long id) {
        return jdbc.sql("SELECT * FROM sel_ai_run WHERE id = ?")
                .param(id)
                .query(PipelineRepository::aiRun)
                .optional();
    }

    /** 某个对象当天最近一次某用途的 AI 产出（重跑复用：聚类、重排、品牌初筛同一输入不再花钱）。 */
    public Optional<AiRunRow> latestRun(
            String refType, long refId, String purpose, String inputHash, LocalDate bizDate) {
        return jdbc.sql("""
                        SELECT * FROM sel_ai_run WHERE ref_type = ? AND ref_id = ? AND purpose = ? AND input_hash = ? AND biz_date = ?
                           AND outcome = 'OK' ORDER BY id DESC LIMIT 1""")
                .params(refType, refId, purpose, inputHash, bizDate)
                .query(PipelineRepository::aiRun)
                .optional();
    }

    /** 某对象某用途最近一次 AI 产出（不论结果；X3 上架文案草稿）。 */
    public Optional<AiRunRow> latestByPurpose(String refType, long refId, String purpose) {
        return jdbc.sql(
                        "SELECT * FROM sel_ai_run WHERE ref_type = ? AND ref_id = ? AND purpose = ? ORDER BY created_at DESC, id DESC LIMIT 1")
                .params(refType, refId, purpose)
                .query(PipelineRepository::aiRun)
                .optional();
    }
}
