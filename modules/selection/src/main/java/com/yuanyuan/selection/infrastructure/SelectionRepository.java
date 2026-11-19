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

/** 选品 X1 的数据访问（JdbcClient；只读写 sel_* 表）。时间列一律 UTC。 */
@Repository
public class SelectionRepository {

    private final JdbcClient jdbc;

    public SelectionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ConfigRow(
            String sourceCode,
            boolean enabled,
            String schedule,
            String settingsJson,
            String complianceClass,
            Long complianceConfirmedBy,
            LocalDateTime complianceConfirmedAt,
            String contractNo,
            LocalDate contractExpiresAt,
            BigDecimal weight,
            LocalDateTime lastRunAt,
            String lastStatus,
            String lastError,
            int version) {}

    public record SignalRow(
            long id,
            String sourceCode,
            LocalDate bizDate,
            String dedupKey,
            String kind,
            String text,
            String categoryHint,
            String metricType,
            BigDecimal rawValue,
            BigDecimal growth,
            String evidenceJson,
            String productHintJson,
            String region,
            LocalDateTime observedAt,
            LocalDateTime windowFrom,
            LocalDateTime windowTo,
            long createdBy) {}

    public record RunRow(
            LocalDate bizDate,
            String sourceCode,
            String phase,
            String status,
            int signalCount,
            String errorKind,
            int attempts,
            LocalDateTime startedAt,
            LocalDateTime finishedAt) {}

    public record SignalListRow(
            long id,
            String sourceCode,
            LocalDate bizDate,
            String kind,
            String text,
            String metricType,
            BigDecimal rawValue,
            String evidenceJson,
            LocalDateTime observedAt) {}

    // ---------------------------------------------------------------- 来源配置

    public List<ConfigRow> configs() {
        return jdbc.sql("SELECT * FROM sel_source_config ORDER BY source_code")
                .query(SelectionRepository::config)
                .list();
    }

    public Optional<ConfigRow> config(String code) {
        return jdbc.sql("SELECT * FROM sel_source_config WHERE source_code = ?")
                .param(code)
                .query(SelectionRepository::config)
                .optional();
    }

    /** 补一行缺省配置（未启用、权重 1.0）；已有则不动。 */
    public void insertDefault(String code, String compliance, String schedule, LocalDateTime now) {
        jdbc.sql(
                        "INSERT IGNORE INTO sel_source_config (source_code, enabled, schedule, compliance_class, weight, version,"
                                + " updated_by, created_at, updated_at) VALUES (?, 0, ?, ?, 1.00, 0, 0, ?, ?)")
                .params(code, schedule, compliance, now, now)
                .update();
    }

    /** 条件更新（version）；返回影响行数，0 为冲突。 */
    public int updateConfig(
            String code,
            int version,
            boolean enabled,
            String compliance,
            Long confirmedBy,
            LocalDateTime confirmedAt,
            BigDecimal weight,
            String settingsJson,
            String contractNo,
            LocalDate contractExpiresAt,
            long operatorId,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE sel_source_config
                           SET enabled = ?, compliance_class = ?, compliance_confirmed_by = ?, compliance_confirmed_at = ?, weight = ?,
                               settings = ?, contract_no = ?, contract_expires_at = ?, updated_by = ?, updated_at = ?,
                               version = version + 1
                         WHERE source_code = ? AND version = ?""")
                .params(
                        enabled ? 1 : 0,
                        compliance,
                        confirmedBy,
                        confirmedAt,
                        weight,
                        settingsJson,
                        contractNo,
                        contractExpiresAt,
                        operatorId,
                        now,
                        code,
                        version)
                .update();
    }

    /** 声明的合规等级变了（包升级）时跟随提供方。 */
    public void syncCompliance(String code, String compliance, LocalDateTime now) {
        jdbc.sql("UPDATE sel_source_config SET compliance_class = ?, updated_at = ?, version = version + 1"
                        + " WHERE source_code = ? AND compliance_class <> ?")
                .params(compliance, now, code, compliance)
                .update();
    }

    /** 合同过期自动停用。 */
    public int disableExpired(String code, LocalDateTime now) {
        return jdbc.sql(
                        "UPDATE sel_source_config SET enabled = 0, last_status = 'SKIPPED', last_error = 'CONTRACT_EXPIRED',"
                                + " updated_at = ?, version = version + 1 WHERE source_code = ? AND enabled = 1")
                .params(now, code)
                .update();
    }

    public void markLastRun(String code, String status, String error, LocalDateTime at) {
        jdbc.sql("UPDATE sel_source_config SET last_run_at = ?, last_status = ?, last_error = ? WHERE source_code = ?")
                .params(at, status, error, code)
                .update();
    }

    public long contractsExpiringBy(LocalDate date) {
        return jdbc.sql(
                        "SELECT COUNT(*) FROM sel_source_config WHERE enabled = 1 AND compliance_class = 'LICENSED_VENDOR'"
                                + " AND (contract_expires_at IS NULL OR contract_expires_at <= ?)")
                .param(date)
                .query(Long.class)
                .single();
    }

    // ---------------------------------------------------------------- 信号

    /** 同一来源、业务日、去重键已有即跳过；返回是否新插入。 */
    public boolean insertSignal(SignalRow s, LocalDateTime now) {
        return jdbc.sql("""
                        INSERT IGNORE INTO sel_signal (id, source_code, biz_date, dedup_key, kind, text, category_hint, metric_type,
                               raw_value, growth, evidence, product_hint, region, observed_at, window_from, window_to, created_by, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                        .params(
                                s.id(),
                                s.sourceCode(),
                                s.bizDate(),
                                s.dedupKey(),
                                s.kind(),
                                s.text(),
                                s.categoryHint(),
                                s.metricType(),
                                s.rawValue(),
                                s.growth(),
                                s.evidenceJson(),
                                s.productHintJson(),
                                s.region(),
                                s.observedAt(),
                                s.windowFrom(),
                                s.windowTo(),
                                s.createdBy(),
                                now)
                        .update()
                == 1;
    }

    /** 任何业务日里有没有这个去重键（人工导入跨天去重）。 */
    public boolean signalExists(String sourceCode, String dedupKey) {
        return jdbc.sql("SELECT COUNT(*) FROM sel_signal WHERE source_code = ? AND dedup_key = ?")
                        .params(sourceCode, dedupKey)
                        .query(Long.class)
                        .single()
                > 0;
    }

    public long countSignals(String sourceCode, LocalDate bizDate) {
        return jdbc.sql("SELECT COUNT(*) FROM sel_signal WHERE source_code = ? AND biz_date = ?")
                .params(sourceCode, bizDate)
                .query(Long.class)
                .single();
    }

    /** 当天信号里出现最多的主题（各来源合计，排除问卷自报来源）。 */
    public List<String> topSubjects(LocalDate bizDate, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT text FROM sel_signal
                         WHERE biz_date = ? AND (category_hint IS NULL OR category_hint <> 'self-reported-source')
                         GROUP BY text
                         ORDER BY COUNT(DISTINCT source_code) DESC, COUNT(*) DESC, MAX(raw_value) DESC, text
                         LIMIT ?""").params(bizDate, limit).query(String.class).list();
    }

    public List<SignalListRow> recentSignals(String sourceCode, int limit) {
        String where = sourceCode == null || sourceCode.isBlank() ? "" : " WHERE source_code = ?";
        var spec =
                jdbc.sql("SELECT id, source_code, biz_date, kind, text, metric_type, raw_value, evidence, observed_at"
                        + " FROM sel_signal" + where + " ORDER BY created_at DESC, id DESC LIMIT ?");
        if (!where.isEmpty()) {
            spec = spec.param(sourceCode);
        }
        return spec.param(limit)
                .query((rs, i) -> new SignalListRow(
                        rs.getLong("id"),
                        rs.getString("source_code"),
                        rs.getObject("biz_date", LocalDate.class),
                        rs.getString("kind"),
                        rs.getString("text"),
                        rs.getString("metric_type"),
                        rs.getBigDecimal("raw_value"),
                        rs.getString("evidence"),
                        ts(rs, "observed_at")))
                .list();
    }

    /** 删除某个业务日之前的信号（每批 1000 行）；sourceCode 为空表示全部来源。返回删除行数。 */
    public int purgeBefore(String sourceCode, LocalDate before) {
        int total = 0;
        int n;
        do {
            n = sourceCode == null
                    ? jdbc.sql("DELETE FROM sel_signal WHERE biz_date < ? LIMIT 1000")
                            .param(before)
                            .update()
                    : jdbc.sql("DELETE FROM sel_signal WHERE source_code = ? AND biz_date < ? LIMIT 1000")
                            .params(sourceCode, before)
                            .update();
            total += n;
        } while (n == 1000);
        return total;
    }

    // ---------------------------------------------------------------- 采集记录

    /** 一个业务日 × 来源一行：重跑覆盖状态与条数并累加 attempts。 */
    public void upsertRun(
            long id,
            LocalDate bizDate,
            String sourceCode,
            String phase,
            String status,
            int count,
            String errorKind,
            String errorDetail,
            LocalDateTime startedAt,
            LocalDateTime finishedAt) {
        jdbc.sql("""
                        INSERT INTO sel_collect_run (id, biz_date, source_code, phase, status, signal_count, error_kind, error_detail,
                               attempts, started_at, finished_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)
                        ON DUPLICATE KEY UPDATE phase = VALUES(phase), status = VALUES(status), signal_count = VALUES(signal_count),
                               error_kind = VALUES(error_kind), error_detail = VALUES(error_detail), attempts = attempts + 1,
                               started_at = VALUES(started_at), finished_at = VALUES(finished_at)""")
                .params(id, bizDate, sourceCode, phase, status, count, errorKind, errorDetail, startedAt, finishedAt)
                .update();
    }

    public Optional<RunRow> run(LocalDate bizDate, String sourceCode) {
        return jdbc.sql("SELECT * FROM sel_collect_run WHERE biz_date = ? AND source_code = ?")
                .params(bizDate, sourceCode)
                .query(SelectionRepository::run)
                .optional();
    }

    public List<RunRow> recentRuns(int limit) {
        return jdbc.sql("SELECT * FROM sel_collect_run ORDER BY biz_date DESC, source_code LIMIT ?")
                .param(limit)
                .query(SelectionRepository::run)
                .list();
    }

    // ---------------------------------------------------------------- 映射

    private static ConfigRow config(ResultSet rs, int i) throws SQLException {
        Long confirmedBy = rs.getObject("compliance_confirmed_by", Long.class);
        return new ConfigRow(
                rs.getString("source_code"),
                rs.getInt("enabled") == 1,
                rs.getString("schedule"),
                rs.getString("settings"),
                rs.getString("compliance_class"),
                confirmedBy,
                ts(rs, "compliance_confirmed_at"),
                rs.getString("contract_no"),
                rs.getObject("contract_expires_at", LocalDate.class),
                rs.getBigDecimal("weight"),
                ts(rs, "last_run_at"),
                rs.getString("last_status"),
                rs.getString("last_error"),
                rs.getInt("version"));
    }

    private static RunRow run(ResultSet rs, int i) throws SQLException {
        return new RunRow(
                rs.getObject("biz_date", LocalDate.class),
                rs.getString("source_code"),
                rs.getString("phase"),
                rs.getString("status"),
                rs.getInt("signal_count"),
                rs.getString("error_kind"),
                rs.getInt("attempts"),
                ts(rs, "started_at"),
                ts(rs, "finished_at"));
    }

    private static LocalDateTime ts(ResultSet rs, String col) throws SQLException {
        return rs.getObject(col, LocalDateTime.class);
    }
}
