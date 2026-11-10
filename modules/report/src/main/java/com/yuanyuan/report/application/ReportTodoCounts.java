package com.yuanyuan.report.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 报表待办计数（管理后台 #1 管理员 / 财务角色：钱货一致性异常、金额差异、库存对账差异；变更 iteration-4 #386）。只读本模块的表（主数据源）。
 */
@Component
class ReportTodoCounts implements TodoCountApi {

    static final Set<String> TYPES =
            Set.of("TAX_NEXUS_ATTENTION", "CONSISTENCY_DIFF_OPEN", "AMOUNT_DIFF_OPEN", "INVENTORY_RECON_DIFF");

    private final JdbcClient jdbc;

    ReportTodoCounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<String> types() {
        return TYPES;
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String t : requested(types)) {
            String sql = switch (t) {
                case "CONSISTENCY_DIFF_OPEN" -> "SELECT COUNT(*) FROM consistency_diff WHERE status = 'OPEN'";
                case "AMOUNT_DIFF_OPEN" -> "SELECT COUNT(*) FROM amount_check_diff WHERE status = 'OPEN'";
                case "INVENTORY_RECON_DIFF" ->
                    "SELECT COUNT(*) FROM inventory_recon_diff WHERE status = 'OPEN' AND confirmed = 1";
                default -> null;
            };
            if (sql != null) {
                out.put(t, jdbc.sql(sql).query(Long.class).single());
            }
        }
        return out;
    }
}
