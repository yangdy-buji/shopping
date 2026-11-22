package com.yuanyuan.agent.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 巡检（平台 SPI 计划 AI1 第二批）：规则开关 agt_patrol_rule、发现去重 agt_patrol_finding、AI 花费按日汇总（agt_ai_call）。 */
@Repository
public class PatrolRepository {

    private final JdbcClient jdbc;

    public PatrolRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 规则编码 → 是否启用（没有行的规则按启用）。 */
    public Map<String, Boolean> ruleSwitches() {
        return jdbc
                .sql("SELECT rule_code, enabled FROM agt_patrol_rule")
                .query((rs, i) -> Map.entry(rs.getString(1), rs.getBoolean(2)))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public void setRule(String rule, boolean enabled, long by, LocalDateTime now) {
        int n = jdbc.sql("UPDATE agt_patrol_rule SET enabled = ?, updated_by = ?, updated_at = ?, version = version + 1"
                        + " WHERE rule_code = ?")
                .params(enabled ? 1 : 0, by, now, rule)
                .update();
        if (n == 0) {
            jdbc.sql("INSERT INTO agt_patrol_rule (rule_code, enabled, updated_by, updated_at, version)"
                            + " VALUES (?, ?, ?, ?, 0)")
                    .params(rule, enabled ? 1 : 0, by, now)
                    .update();
        }
    }

    public Optional<LocalDateTime> lastReported(String rule, String target) {
        return jdbc.sql("SELECT last_reported_at FROM agt_patrol_finding WHERE rule_code = ? AND target = ?")
                .params(rule, target)
                .query(LocalDateTime.class)
                .optional();
    }

    public void reported(String rule, String target, long runId, LocalDateTime now) {
        int n = jdbc.sql("UPDATE agt_patrol_finding SET last_reported_at = ?, run_id = ?, times = times + 1"
                        + " WHERE rule_code = ? AND target = ?")
                .params(now, runId, rule, target)
                .update();
        if (n == 0) {
            jdbc.sql("INSERT INTO agt_patrol_finding (rule_code, target, last_reported_at, run_id, times)"
                            + " VALUES (?, ?, ?, ?, 1)")
                    .params(rule, target, now, runId)
                    .update();
        }
    }

    /** [from, to) 的 AI 花费（美元）。 */
    public BigDecimal aiCost(LocalDateTime from, LocalDateTime to) {
        return jdbc.sql("SELECT COALESCE(SUM(cost_usd), 0) FROM agt_ai_call WHERE created_at >= ? AND created_at < ?")
                .params(from, to)
                .query(BigDecimal.class)
                .single();
    }
}
