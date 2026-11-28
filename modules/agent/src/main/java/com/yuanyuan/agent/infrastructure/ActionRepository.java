package com.yuanyuan.agent.infrastructure;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 动作网关与收件箱的表（V202612229387：agt_action_def / policy / run / inbox_item / counter）；时间参数一律 UTC LocalDateTime。 */
@Repository
public class ActionRepository {

    private final JdbcClient jdbc;

    public ActionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 动作登记

    public record DefRow(
            String actionCode,
            String name,
            boolean rollbackable,
            boolean externalVisible,
            boolean riskIrreversible,
            boolean riskMoney,
            boolean riskBuyerVisible,
            boolean riskLegal,
            String limitKeysJson) {}

    /** 启动时写入或刷新（web 与 worker 都会启动，用 ON DUPLICATE KEY）。 */
    public void upsertDef(DefRow d, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO agt_action_def (action_code, name, rollbackable, external_visible, risk_irreversible, risk_money,
                          risk_buyer_visible, risk_legal, limit_keys, created_at, updated_at)
                        VALUES (:code, :name, :rb, :ext, :ri, :rm, :rv, :rl, :keys, :now, :now)
                        ON DUPLICATE KEY UPDATE name = VALUES(name), rollbackable = VALUES(rollbackable),
                          external_visible = VALUES(external_visible), risk_irreversible = VALUES(risk_irreversible),
                          risk_money = VALUES(risk_money), risk_buyer_visible = VALUES(risk_buyer_visible),
                          risk_legal = VALUES(risk_legal), limit_keys = VALUES(limit_keys), updated_at = VALUES(updated_at)""")
                .param("code", d.actionCode())
                .param("name", d.name())
                .param("rb", d.rollbackable())
                .param("ext", d.externalVisible())
                .param("ri", d.riskIrreversible())
                .param("rm", d.riskMoney())
                .param("rv", d.riskBuyerVisible())
                .param("rl", d.riskLegal())
                .param("keys", d.limitKeysJson())
                .param("now", now)
                .update();
    }

    // ---------------------------------------------------------------- 策略

    public record PolicyRow(
            long id,
            String actionCode,
            String bizCode,
            String level,
            String limitsJson,
            boolean shadow,
            long changedBy,
            LocalDateTime changedAt,
            int version) {}

    private static PolicyRow policy(ResultSet rs, int n) throws SQLException {
        return new PolicyRow(
                rs.getLong("id"),
                rs.getString("action_code"),
                rs.getString("biz_code"),
                rs.getString("level"),
                rs.getString("limits"),
                rs.getBoolean("shadow"),
                rs.getLong("changed_by"),
                time(rs, "changed_at"),
                rs.getInt("version"));
    }

    /** 某动作在各身份上的策略（键为身份编码）。 */
    public Map<String, PolicyRow> policies(String actionCode) {
        Map<String, PolicyRow> out = new LinkedHashMap<>();
        jdbc.sql("SELECT * FROM agt_action_policy WHERE action_code = ? ORDER BY biz_code")
                .param(actionCode)
                .query(ActionRepository::policy)
                .list()
                .forEach(p -> out.put(p.bizCode(), p));
        return out;
    }

    public void insertPolicy(PolicyRow p, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO agt_action_policy (id, action_code, biz_code, level, limits, shadow, changed_by, changed_at, version, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?)""")
                .params(
                        p.id(),
                        p.actionCode(),
                        p.bizCode(),
                        p.level(),
                        p.limitsJson(),
                        p.shadow(),
                        p.changedBy(),
                        now,
                        now)
                .update();
    }

    public int updatePolicy(
            String actionCode,
            String bizCode,
            String level,
            String limitsJson,
            boolean shadow,
            long by,
            int version,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_action_policy SET level = ?, limits = ?, shadow = ?, changed_by = ?, changed_at = ?, version = version + 1
                        WHERE action_code = ? AND biz_code = ? AND version = ?""")
                .params(level, limitsJson, shadow, by, now, actionCode, bizCode, version)
                .update();
    }

    public int deletePolicy(String actionCode, String bizCode, int version) {
        return jdbc.sql("DELETE FROM agt_action_policy WHERE action_code = ? AND biz_code = ? AND version = ?")
                .params(actionCode, bizCode, version)
                .update();
    }

    // ---------------------------------------------------------------- 动作记录

    public record RunRow(
            long id,
            String actionCode,
            String bizCode,
            String idempotencyKey,
            String source,
            Long aiCallId,
            String evidenceHash,
            String evidenceSummary,
            boolean tainted,
            String inputJson,
            String executedInputJson,
            String level,
            String policyLevel,
            String levelSource,
            String flags,
            String target,
            String dryRunJson,
            String validationError,
            String resultJson,
            String rollbackHandle,
            boolean autoExecuted,
            String shadowDecision,
            String status,
            Long executedBy,
            LocalDateTime executedAt,
            Long rolledBackBy,
            LocalDateTime rolledBackAt,
            int version,
            LocalDateTime createdAt) {}

    private static RunRow run(ResultSet rs, int n) throws SQLException {
        return new RunRow(
                rs.getLong("id"),
                rs.getString("action_code"),
                rs.getString("biz_code"),
                rs.getString("idempotency_key"),
                rs.getString("source"),
                (Long) rs.getObject("ai_call_id", Long.class),
                rs.getString("evidence_hash"),
                rs.getString("evidence_summary"),
                rs.getBoolean("tainted"),
                rs.getString("input_json"),
                rs.getString("executed_input_json"),
                rs.getString("level"),
                rs.getString("policy_level"),
                rs.getString("level_source"),
                rs.getString("flags"),
                rs.getString("target"),
                rs.getString("dry_run_json"),
                rs.getString("validation_error"),
                rs.getString("result_json"),
                rs.getString("rollback_handle"),
                rs.getBoolean("auto_executed"),
                rs.getString("shadow_decision"),
                rs.getString("status"),
                (Long) rs.getObject("executed_by", Long.class),
                time(rs, "executed_at"),
                (Long) rs.getObject("rolled_back_by", Long.class),
                time(rs, "rolled_back_at"),
                rs.getInt("version"),
                time(rs, "created_at"));
    }

    /** 插入一条动作记录；幂等键重复时抛 DuplicateKeyException。 */
    public void insertRun(RunRow r, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO agt_action_run (id, action_code, biz_code, idempotency_key, source, ai_call_id, evidence_hash,
                          evidence_summary, tainted, input_json, level, policy_level, level_source, flags, target, dry_run_json,
                          validation_error, status, version, created_at, updated_at)
                        VALUES (:id, :code, :biz, :key, :source, :ai, :eh, :es, :tainted, :input, :level, :plevel, :lsrc, :flags,
                          :target, :dry, :verr, :status, 0, :now, :now)""")
                .param("id", r.id())
                .param("code", r.actionCode())
                .param("biz", r.bizCode())
                .param("key", r.idempotencyKey())
                .param("source", r.source())
                .param("ai", r.aiCallId())
                .param("eh", r.evidenceHash())
                .param("es", r.evidenceSummary())
                .param("tainted", r.tainted())
                .param("input", r.inputJson())
                .param("level", r.level())
                .param("plevel", r.policyLevel())
                .param("lsrc", r.levelSource())
                .param("flags", r.flags())
                .param("target", r.target())
                .param("dry", r.dryRunJson())
                .param("verr", r.validationError())
                .param("status", r.status())
                .param("now", now)
                .update();
    }

    public Optional<RunRow> runByKey(String idempotencyKey) {
        return jdbc.sql("SELECT * FROM agt_action_run WHERE idempotency_key = ?")
                .param(idempotencyKey)
                .query(ActionRepository::run)
                .optional();
    }

    public Optional<RunRow> run(long id) {
        return jdbc.sql("SELECT * FROM agt_action_run WHERE id = ?")
                .param(id)
                .query(ActionRepository::run)
                .optional();
    }

    /** 记为已执行（条件：当前状态在 {@code from} 之内）。 */
    public int markExecuted(
            long id,
            List<String> from,
            String executedInputJson,
            String resultJson,
            String rollbackHandle,
            boolean auto,
            long executedBy,
            String shadowDecision,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_action_run SET status = 'EXECUTED', executed_input_json = :edited, result_json = :result,
                          rollback_handle = :handle, auto_executed = :auto, executed_by = :by, executed_at = :now,
                          shadow_decision = COALESCE(:shadow, shadow_decision), version = version + 1, updated_at = :now
                        WHERE id = :id AND status IN (:from)""")
                .param("edited", executedInputJson)
                .param("result", resultJson)
                .param("handle", rollbackHandle)
                .param("auto", auto)
                .param("by", executedBy)
                .param("shadow", shadowDecision)
                .param("now", now)
                .param("id", id)
                .param("from", from)
                .update();
    }

    /** 改状态（条件：当前状态在 {@code from} 之内）；{@code shadowDecision} 为空不改。 */
    public int markStatus(long id, List<String> from, String to, String shadowDecision, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_action_run SET status = :to, shadow_decision = COALESCE(:shadow, shadow_decision),
                          version = version + 1, updated_at = :now
                        WHERE id = :id AND status IN (:from)""")
                .param("to", to)
                .param("shadow", shadowDecision)
                .param("now", now)
                .param("id", id)
                .param("from", from)
                .update();
    }

    public int markRolledBack(long id, long by, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_action_run SET status = 'ROLLED_BACK', rolled_back_by = ?, rolled_back_at = ?, version = version + 1,
                          updated_at = ?
                        WHERE id = ? AND status = 'EXECUTED' AND rollback_handle IS NOT NULL""").params(by, now, now, id).update();
    }

    // ---------------------------------------------------------------- 收件箱

    public record InboxRow(
            long id,
            long runId,
            String actionCode,
            String bizCode,
            String type,
            String status,
            String level,
            String levelSource,
            String flags,
            String target,
            String summary,
            String impact,
            String rejectReason,
            String rejectNote,
            Long decidedBy,
            LocalDateTime decidedAt,
            Boolean approvedWithoutEdit,
            int version,
            LocalDateTime createdAt) {}

    private static InboxRow inbox(ResultSet rs, int n) throws SQLException {
        Object awe = rs.getObject("approved_without_edit");
        return new InboxRow(
                rs.getLong("id"),
                rs.getLong("run_id"),
                rs.getString("action_code"),
                rs.getString("biz_code"),
                rs.getString("type"),
                rs.getString("status"),
                rs.getString("level"),
                rs.getString("level_source"),
                rs.getString("flags"),
                rs.getString("target"),
                rs.getString("summary"),
                rs.getString("impact"),
                rs.getString("reject_reason"),
                rs.getString("reject_note"),
                (Long) rs.getObject("decided_by", Long.class),
                time(rs, "decided_at"),
                awe == null ? null : ((Number) awe).intValue() == 1,
                rs.getInt("version"),
                time(rs, "created_at"));
    }

    public void insertInbox(InboxRow i, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO agt_inbox_item (id, run_id, action_code, biz_code, type, status, level, level_source, flags, target,
                          summary, impact, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)""")
                .params(
                        i.id(),
                        i.runId(),
                        i.actionCode(),
                        i.bizCode(),
                        i.type(),
                        i.status(),
                        i.level(),
                        i.levelSource(),
                        i.flags(),
                        i.target(),
                        i.summary(),
                        i.impact(),
                        now,
                        now)
                .update();
    }

    public Optional<InboxRow> inbox(long id) {
        return jdbc.sql("SELECT * FROM agt_inbox_item WHERE id = ?")
                .param(id)
                .query(ActionRepository::inbox)
                .optional();
    }

    public Optional<InboxRow> inboxByRun(long runId) {
        return jdbc.sql("SELECT * FROM agt_inbox_item WHERE run_id = ?")
                .param(runId)
                .query(ActionRepository::inbox)
                .optional();
    }

    /** 某对象上待处理的条目（新的在前）。 */
    public List<InboxRow> pendingInbox(String actionCode, String target) {
        return jdbc.sql("SELECT * FROM agt_inbox_item WHERE action_code = ? AND target = ? AND status = 'PENDING'"
                        + " ORDER BY created_at DESC, id DESC LIMIT 20")
                .params(actionCode, target)
                .query(ActionRepository::inbox)
                .list();
    }

    /** 处理一条待处理条目（条件：PENDING 且版本一致）。 */
    public int decideInbox(
            long id,
            int version,
            String status,
            long by,
            String rejectReason,
            String rejectNote,
            Boolean approvedWithoutEdit,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_inbox_item SET status = :status, decided_by = :by, decided_at = :now, reject_reason = :reason,
                          reject_note = :note, approved_without_edit = :awe, version = version + 1, updated_at = :now
                        WHERE id = :id AND status = 'PENDING' AND version = :version""")
                .param("status", status)
                .param("by", by)
                .param("now", now)
                .param("reason", rejectReason)
                .param("note", rejectNote)
                .param("awe", approvedWithoutEdit)
                .param("id", id)
                .param("version", version)
                .update();
    }

    /** 列表（新的在前）。 */
    public List<InboxRow> listInbox(String status, String type, String actionCode, int offset, int limit) {
        return listInbox(status, type, actionCode, null, offset, limit);
    }

    /** @param source 动作记录的触发来源（{@code ROLE:cs}），空为全部（AI1） */
    public List<InboxRow> listInbox(
            String status, String type, String actionCode, String source, int offset, int limit) {
        return listInbox(status, type, actionCode, source, false, offset, limit);
    }

    /** @param csOnly 只列客服类动作（{@link com.yuanyuan.agent.api.InboxScope#CUSTOMER_SERVICE}，变更 5-#795） */
    public List<InboxRow> listInbox(
            String status, String type, String actionCode, String source, boolean csOnly, int offset, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM agt_inbox_item WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        where(sql, args, status, type, actionCode, source, csOnly);
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.sql(sql.toString())
                .params(args)
                .query(ActionRepository::inbox)
                .list();
    }

    public long countInbox(String status, String type, String actionCode) {
        return countInbox(status, type, actionCode, null);
    }

    public long countInbox(String status, String type, String actionCode, String source) {
        return countInbox(status, type, actionCode, source, false);
    }

    public long countInbox(String status, String type, String actionCode, String source, boolean csOnly) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM agt_inbox_item WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        where(sql, args, status, type, actionCode, source, csOnly);
        return jdbc.sql(sql.toString()).params(args).query(Long.class).single();
    }

    private static void where(
            StringBuilder sql,
            List<Object> args,
            String status,
            String type,
            String actionCode,
            String source,
            boolean csOnly) {
        if (csOnly) {
            sql.append(" AND (action_code LIKE ?");
            args.add(com.yuanyuan.agent.api.InboxScope.CS_PREFIX + "%");
            for (String code : new java.util.TreeSet<>(com.yuanyuan.agent.api.InboxScope.CS_EXTRA_CODES)) {
                sql.append(" OR action_code = ?");
                args.add(code);
            }
            sql.append(")");
        }
        if (source != null && !source.isBlank()) {
            sql.append(
                    " AND EXISTS (SELECT 1 FROM agt_action_run r WHERE r.id = agt_inbox_item.run_id AND r.source = ?)");
            args.add(source);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        if (type != null && !type.isBlank()) {
            sql.append(" AND type = ?");
            args.add(type);
        }
        if (actionCode != null && !actionCode.isBlank()) {
            sql.append(" AND action_code = ?");
            args.add(actionCode);
        }
    }

    /**
     * 某动作在某对象上自某时刻起已生效（含之后被撤销的）的次数（AI1：L1 时网关不计数，动作在 {@code validate} 里按它自查按对象的上限）。
     */
    public long countExecutedSince(String actionCode, String target, LocalDateTime since) {
        return jdbc.sql("SELECT COUNT(*) FROM agt_action_run WHERE action_code = ? AND target = ?"
                        + " AND status IN ('EXECUTED', 'ROLLED_BACK') AND executed_at >= ?")
                .params(actionCode, target, since)
                .query(Long.class)
                .single();
    }

    /** 某动作自某时刻起已生效（含之后被撤销的）的试运行金额合计（AI1 第三批：每日金额上限在 L1 时自查）。 */
    public java.math.BigDecimal sumExecutedAmountSince(String actionCode, LocalDateTime since) {
        return jdbc.sql(
                        "SELECT COALESCE(SUM(CAST(JSON_UNQUOTE(JSON_EXTRACT(dry_run_json, '$.amount')) AS DECIMAL(18,2))), 0)"
                                + " FROM agt_action_run WHERE action_code = ? AND status IN ('EXECUTED', 'ROLLED_BACK')"
                                + " AND executed_at >= ?")
                .params(actionCode, since)
                .query(java.math.BigDecimal.class)
                .single();
    }

    // ---------------------------------------------------------------- 限额计数

    /**
     * 原子占用一次计数：行不存在先建，再以条件更新累加；加完超过上限（为空不限）则不改、返回 false。
     */
    public boolean reserve(
            String actionCode,
            String bizCode,
            String scopeKey,
            String window,
            LocalDate windowStart,
            Integer maxCount,
            BigDecimal maxAmount,
            BigDecimal amount,
            LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO agt_action_counter (action_code, biz_code, scope_key, window_kind, window_start, used_count, used_amount, updated_at)
                        VALUES (?, ?, ?, ?, ?, 0, 0, ?)
                        ON DUPLICATE KEY UPDATE action_code = action_code""")
                .params(actionCode, bizCode, scopeKey, window, windowStart, now)
                .update();
        return jdbc.sql("""
                        UPDATE agt_action_counter SET used_count = used_count + 1, used_amount = used_amount + :amount, updated_at = :now
                        WHERE action_code = :code AND biz_code = :biz AND scope_key = :scope AND window_kind = :window
                          AND window_start = :start
                          AND (:maxCount IS NULL OR used_count + 1 <= :maxCount)
                          AND (:maxAmount IS NULL OR used_amount + :amount <= :maxAmount)""")
                        .param("amount", amount)
                        .param("now", now)
                        .param("code", actionCode)
                        .param("biz", bizCode)
                        .param("scope", scopeKey)
                        .param("window", window)
                        .param("start", windowStart)
                        .param("maxCount", maxCount)
                        .param("maxAmount", maxAmount)
                        .update()
                == 1;
    }

    /** 撤回一次占用（同一提交里后面的计数超限时）。 */
    public void release(
            String actionCode,
            String bizCode,
            String scopeKey,
            String window,
            LocalDate windowStart,
            BigDecimal amount,
            LocalDateTime now) {
        jdbc.sql("""
                        UPDATE agt_action_counter SET used_count = used_count - 1, used_amount = used_amount - ?, updated_at = ?
                        WHERE action_code = ? AND biz_code = ? AND scope_key = ? AND window_kind = ? AND window_start = ?""")
                .params(amount, now, actionCode, bizCode, scopeKey, window, windowStart)
                .update();
    }

    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class);
    }
}
