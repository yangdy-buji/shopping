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
 * 不高于预警阈值（行上为空取 sourcing_setting 默认值）。STOCK_COST_MISSING：有在库数量（可售 + 预占 + 已扣减未出库）但没有入库成本（offer_cost）
 * 的 offer——出库按 0 记自营 COGS，需补录带单价的入库单（检查表 D3，变更 iteration-4 #400）。只读本模块的表。
 */
@Component
class InventoryTodoCounts implements TodoCountApi {

    static final Set<String> TYPES = Set.of("STOCK_LOW", "STOCK_COST_MISSING");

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
                    jdbc.sql(
                                    """
                                    SELECT COUNT(DISTINCT s.offer_id) FROM stock s
                                    WHERE (:seller IS NULL OR s.seller_id = :seller)"""
                                            + " AND "
                                            + LowStockAlert.condition(
                                                    "s",
                                                    "COALESCE((SELECT MAX(default_low_stock_threshold) FROM sourcing_setting), 10)"))
                            .param("seller", sellerId)
                            .query(Long.class)
                            .single());
        }
        if (requested(types).contains("STOCK_COST_MISSING")) {
            out.put(
                    "STOCK_COST_MISSING",
                    jdbc.sql("""
                                    SELECT COUNT(DISTINCT s.offer_id) FROM stock s JOIN warehouse w ON w.id = s.warehouse_id
                                    WHERE w.type <> 'SUPPLIER' AND s.offer_deleted = 0 AND (:seller IS NULL OR s.seller_id = :seller)
                                      AND s.available + s.locked + s.committed > 0
                                      AND NOT EXISTS (SELECT 1 FROM offer_cost c WHERE c.offer_id = s.offer_id)""").param("seller", sellerId).query(Long.class).single());
        }
        return out;
    }
}
