package com.yuanyuan.inventory.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 库存待办计数（通知与统计 §8 库存行；变更 iteration-4 #386）。STOCK_LOW：启用仓的库存行可分配量（可售 − 安全库存）
 * 不高于预警阈值（行上为空取 sourcing_setting 默认值）。只读本模块的表。
 */
@Component
class InventoryTodoCounts implements TodoCountApi {

    static final Set<String> TYPES = Set.of("STOCK_LOW");

    private final JdbcClient jdbc;

    InventoryTodoCounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<String> types() {
        return TYPES;
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (requested(types).contains("STOCK_LOW")) {
            out.put(
                    "STOCK_LOW",
                    jdbc.sql("""
                                    SELECT COUNT(*) FROM stock s JOIN warehouse w ON w.id = s.warehouse_id
                                    WHERE w.status = 'ACTIVE' AND (:seller IS NULL OR s.seller_id = :seller)
                                      AND s.available - s.safety_stock <= COALESCE(s.low_stock_threshold,
                                          (SELECT MAX(default_low_stock_threshold) FROM sourcing_setting), 10)""").param("seller", sellerId).query(Long.class).single());
        }
        return out;
    }
}
