package com.yuanyuan.inventory.application;

/**
 * 后台“库存预警”的统一口径（工作台待办 STOCK_LOW 与库存列表“只看低库存”共用，后台验收 2026-12-18 D2，用户同意）：
 * <ul>
 *   <li>可分配量（可售 − 安全库存）≤ 预警阈值（行上 low_stock_threshold，否则默认阈值）；</li>
 *   <li>只算启用的仓；</li>
 *   <li>已删除的商品不算；</li>
 *   <li>从未入过库的行不算：四个数量都是 0 且除建行（INIT）外没有任何流水，例如默认仓随商品自动建的 0 库存行。</li>
 * </ul>
 * 工作台按商品（offer）计数，列表按行显示。选仓的 lowStock 与 StockLow 事件仍按“可售低于阈值”（{@code StockLevels.isLow}），不在此列。
 */
final class LowStockAlert {

    private LowStockAlert() {}

    /**
     * @param alias stock 表别名（没有别名时传表名 {@code stock}：相关子查询里不带限定的 offer_id 会解析成 stock_log 自己的列）
     * @param thresholdExpr 默认阈值的 SQL 表达式（占位符或子查询）
     */
    static String condition(String alias, String thresholdExpr) {
        String a = alias + ".";
        return a + "offer_deleted = 0 AND " + a + "available - " + a + "safety_stock <= COALESCE(" + a
                + "low_stock_threshold, " + thresholdExpr + ")"
                + " AND " + a + "warehouse_id IN (SELECT id FROM warehouse WHERE status = 'ACTIVE')"
                + " AND (" + a + "available + " + a + "locked + " + a + "committed + " + a + "defective > 0"
                + " OR EXISTS (SELECT 1 FROM stock_log l WHERE l.offer_id = " + a + "offer_id"
                + " AND l.warehouse_id = " + a + "warehouse_id AND l.biz_type <> 'INIT'))";
    }
}
