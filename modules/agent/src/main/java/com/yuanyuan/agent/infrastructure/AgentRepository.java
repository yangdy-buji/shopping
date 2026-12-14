package com.yuanyuan.agent.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** agent 自有表 agt_*（V202612229310）的读写；时间参数一律 UTC LocalDateTime。 */
@Repository
public class AgentRepository {

    private final JdbcClient jdbc;

    public AgentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 提示词

    public record PromptRow(String promptCode, int promptVersion, String contentSha256, String status) {}

    public Optional<PromptRow> prompt(String code, int version) {
        return jdbc.sql("""
                        SELECT prompt_code, prompt_version, content_sha256, status FROM agt_prompt
                        WHERE prompt_code = ? AND prompt_version = ?""")
                .params(code, version)
                .query((rs, n) -> new PromptRow(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4)))
                .optional();
    }

    // ---------------------------------------------------------------- 审计

    /** 一行审计（{@code id} 由调用方生成）。 */
    public record CallRow(
            long id,
            String bizCode,
            String role,
            String skill,
            String promptCode,
            int promptVersion,
            String modelTier,
            String model,
            String providerCode,
            Long batchId,
            String customId,
            String inputHash,
            String outputHash,
            long inputTokens,
            long outputTokens,
            long cacheReadTokens,
            long cacheWriteTokens,
            BigDecimal costUsd,
            String outcome,
            String errorKind,
            long durationMs) {}

    public void insertCall(CallRow r, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO agt_ai_call (id, biz_code, role, skill, prompt_code, prompt_version, model_tier, model,
                          provider_code, batch_id, custom_id, input_hash, output_hash, input_tokens, output_tokens,
                          cache_read_tokens, cache_write_tokens, cost_usd, outcome, error_kind, duration_ms, created_at, updated_at)
                        VALUES (:id, :biz, :role, :skill, :code, :ver, :tier, :model, :provider, :batch, :custom, :in, :out,
                          :it, :ot, :crt, :cwt, :cost, :outcome, :err, :dur, :now, :now)""")
                .param("id", r.id())
                .param("biz", r.bizCode())
                .param("role", r.role())
                .param("skill", r.skill())
                .param("code", r.promptCode())
                .param("ver", r.promptVersion())
                .param("tier", r.modelTier())
                .param("model", r.model())
                .param("provider", r.providerCode())
                .param("batch", r.batchId())
                .param("custom", r.customId())
                .param("in", r.inputHash())
                .param("out", r.outputHash())
                .param("it", r.inputTokens())
                .param("ot", r.outputTokens())
                .param("crt", r.cacheReadTokens())
                .param("cwt", r.cacheWriteTokens())
                .param("cost", r.costUsd())
                .param("outcome", r.outcome())
                .param("err", r.errorKind())
                .param("dur", r.durationMs())
                .param("now", now)
                .update();
    }

    /** 批量条目结束：只改 PENDING 的行（重跑不覆盖）。 */
    public int finishBatchItem(
            long batchId,
            String customId,
            String model,
            String outputHash,
            long inputTokens,
            long outputTokens,
            long cacheReadTokens,
            long cacheWriteTokens,
            BigDecimal cost,
            String outcome,
            String errorKind,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_ai_call SET model = :model, output_hash = :out, input_tokens = :it, output_tokens = :ot,
                          cache_read_tokens = :crt, cache_write_tokens = :cwt, cost_usd = :cost, outcome = :outcome,
                          error_kind = :err, updated_at = :now
                        WHERE batch_id = :batch AND custom_id = :custom AND outcome = 'PENDING'""")
                .param("model", model)
                .param("out", outputHash)
                .param("it", inputTokens)
                .param("ot", outputTokens)
                .param("crt", cacheReadTokens)
                .param("cwt", cacheWriteTokens)
                .param("cost", cost)
                .param("outcome", outcome)
                .param("err", errorKind)
                .param("now", now)
                .param("batch", batchId)
                .param("custom", customId)
                .update();
    }

    public record BatchItemCall(long id, String customId, String outcome) {}

    public List<BatchItemCall> batchItemCalls(long batchId) {
        return jdbc.sql("SELECT id, custom_id, outcome FROM agt_ai_call WHERE batch_id = ? ORDER BY id")
                .param(batchId)
                .query((rs, n) -> new BatchItemCall(rs.getLong(1), rs.getString(2), rs.getString(3)))
                .list();
    }

    /** 删除 cutoff 之前的审计行，每批最多 1000 行。 */
    public int purgeCallsBefore(LocalDateTime cutoff) {
        return jdbc.sql("DELETE FROM agt_ai_call WHERE created_at < ? LIMIT 1000")
                .param(cutoff)
                .update();
    }

    // ---------------------------------------------------------------- 预算

    public record BudgetRow(BigDecimal spentUsd, int version) {}

    public Optional<BudgetRow> budget(String month, String scope) {
        return jdbc.sql("SELECT spent_usd, version FROM agt_ai_budget_month WHERE month = ? AND scope = ?")
                .params(month, scope)
                .query((rs, n) -> new BudgetRow(rs.getBigDecimal(1), rs.getInt(2)))
                .optional();
    }

    /** 某月全部预算行（scope → 已用）。 */
    public java.util.Map<String, BigDecimal> budgets(String month) {
        java.util.Map<String, BigDecimal> out = new java.util.TreeMap<>();
        jdbc.sql("SELECT scope, spent_usd FROM agt_ai_budget_month WHERE month = ?")
                .param(month)
                .query((rs, n) -> java.util.Map.entry(rs.getString(1), rs.getBigDecimal(2)))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    /** 没有本月行时建一行（已有则不动）。 */
    public void ensureBudget(String month, String scope, BigDecimal limit, LocalDateTime now) {
        jdbc.sql("""
                        INSERT IGNORE INTO agt_ai_budget_month (month, scope, limit_usd, spent_usd, version, created_at, updated_at)
                        VALUES (?, ?, ?, 0, 0, ?, ?)""").params(month, scope, limit, now, now).update();
    }

    /** 条件更新累加花费；影响 0 行即并发冲突，由调用方重读重试。 */
    public int addSpent(
            String month, String scope, BigDecimal amount, BigDecimal limit, int version, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_ai_budget_month SET spent_usd = spent_usd + ?, limit_usd = ?, version = version + 1,
                          updated_at = ?
                        WHERE month = ? AND scope = ? AND version = ?""").params(amount, limit, now, month, scope, version).update();
    }

    /**
     * 不带版本条件的累加（变更 iteration-5 #837）：{@code spent_usd = spent_usd + ?} 本身是原子的，版本条件只是让并发的累加互相打回。
     * 带版本的重试用完后用它兜底，花费不再丢。
     */
    public int addSpentAtomic(String month, String scope, BigDecimal amount, BigDecimal limit, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_ai_budget_month SET spent_usd = spent_usd + ?, limit_usd = ?, version = version + 1,
                          updated_at = ?
                        WHERE month = ? AND scope = ?""").params(amount, limit, now, month, scope).update();
    }

    // ---------------------------------------------------------------- 批次

    public record BatchRow(
            long id,
            String providerCode,
            String connectionId,
            String providerBatchId,
            String bizCode,
            String role,
            String skill,
            String purpose,
            int itemCount,
            String outputSchema,
            String status,
            int pollCount,
            int version) {}

    public void insertBatch(BatchRow b, LocalDateTime nextPollAt, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO agt_ai_batch (id, provider_code, connection_id, provider_batch_id, biz_code, role, skill,
                          purpose, item_count, output_schema, status, poll_count, next_poll_at, version, created_at, updated_at)
                        VALUES (:id, :provider, :conn, :pbid, :biz, :role, :skill, :purpose, :n, :schema, :status, 0, :next, 0,
                          :now, :now)""")
                .param("id", b.id())
                .param("provider", b.providerCode())
                .param("conn", b.connectionId())
                .param("pbid", b.providerBatchId())
                .param("biz", b.bizCode())
                .param("role", b.role())
                .param("skill", b.skill())
                .param("purpose", b.purpose())
                .param("n", b.itemCount())
                .param("schema", b.outputSchema())
                .param("status", b.status())
                .param("next", nextPollAt)
                .param("now", now)
                .update();
    }

    /** 预留的批次拿到提供方批次 id 后转 IN_PROGRESS；只改 SUBMITTING 的行。 */
    public int markSubmitted(
            long id,
            String providerCode,
            String connectionId,
            String providerBatchId,
            LocalDateTime nextPollAt,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_ai_batch SET provider_code = ?, connection_id = ?, provider_batch_id = ?, status = 'IN_PROGRESS',
                          next_poll_at = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND status = 'SUBMITTING'""")
                .params(providerCode, connectionId, providerBatchId, nextPollAt, now, id)
                .update();
    }

    /** 提交提供方失败：预留的批次置 FAILED（不轮询）。 */
    public int markSubmitFailed(long id, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_ai_batch SET status = 'FAILED', ended_at = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND status = 'SUBMITTING'""").params(now, now, id).update();
    }

    private static final String BATCH_COLS =
            "id, provider_code, connection_id, provider_batch_id, biz_code, role, skill,"
                    + " purpose, item_count, output_schema, status, poll_count, version";

    private static BatchRow batchRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new BatchRow(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getInt(9),
                rs.getString(10),
                rs.getString(11),
                rs.getInt(12),
                rs.getInt(13));
    }

    public Optional<BatchRow> batch(long id) {
        return jdbc.sql("SELECT " + BATCH_COLS + " FROM agt_ai_batch WHERE id = ?")
                .param(id)
                .query((rs, n) -> batchRow(rs))
                .optional();
    }

    public List<BatchRow> dueBatches(LocalDateTime now, int limit) {
        return jdbc.sql(
                        "SELECT " + BATCH_COLS
                                + " FROM agt_ai_batch WHERE status = 'IN_PROGRESS' AND next_poll_at <= ? ORDER BY next_poll_at LIMIT ?")
                .params(now, limit)
                .query((rs, n) -> batchRow(rs))
                .list();
    }

    public int reschedule(long id, int version, LocalDateTime next, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_ai_batch SET poll_count = poll_count + 1, next_poll_at = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND status = 'IN_PROGRESS' AND version = ?""").params(next, now, id, version).update();
    }

    public int markEnded(
            long id, int version, int succeeded, int errored, int canceled, int expired, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_ai_batch SET status = 'ENDED', succeeded = ?, errored = ?, canceled = ?, expired = ?,
                          poll_count = poll_count + 1, ended_at = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND status = 'IN_PROGRESS' AND version = ?""")
                .params(succeeded, errored, canceled, expired, now, now, id, version)
                .update();
    }
}
