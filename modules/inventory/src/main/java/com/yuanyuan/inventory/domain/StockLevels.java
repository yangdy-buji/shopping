package com.yuanyuan.inventory.domain;

import java.math.BigDecimal;

/** 一个 offer 在一个仓的库存数量（stock 行的值对象）。实际变更由仓储层的条件 UPDATE 完成，这里负责校验与判定。 */
public record StockLevels(
        BigDecimal available, BigDecimal locked, BigDecimal committed, BigDecimal defective, BigDecimal safetyStock) {

    /** 可分配量 = 可售 − 安全库存（不小于 0）；允许动用安全库存时取可售。 */
    public BigDecimal allocatable(boolean useSafetyStock) {
        return useSafetyStock ? available : available.subtract(safetyStock).max(BigDecimal.ZERO);
    }

    /** 可分配口径：可售 − 安全库存 > 0；搜索有货、到货提醒、StockChanged 都用它。 */
    public boolean inStock() {
        return available.subtract(safetyStock).signum() > 0;
    }

    /** 低库存：可售低于阈值。 */
    public boolean isLow(BigDecimal threshold) {
        return available.compareTo(threshold) < 0;
    }

    /** 后台库存预警：可分配量（可售 − 安全库存）不高于阈值（与 LowStockAlert 的 SQL 口径一致，后台验收 2026-12-18 D2）。 */
    public boolean needsRestock(BigDecimal threshold) {
        return available.subtract(safetyStock).compareTo(threshold) <= 0;
    }

    /** 盘点：已付款未出库的货仍在仓内，可售 = 实盘 − 预占 − 已扣减未出库（不小于 0）。 */
    public BigDecimal availableAfterStocktake(BigDecimal counted) {
        return counted.subtract(locked).subtract(committed).max(BigDecimal.ZERO);
    }

    public StockLevels apply(StockDelta d) {
        return new StockLevels(
                available.add(d.available()),
                locked.add(d.locked()),
                committed.add(d.committed()),
                defective.add(d.defective()),
                safetyStock);
    }

    public StockLevels withSafetyStock(BigDecimal safety) {
        return new StockLevels(available, locked, committed, defective, safety);
    }

    /** 四个数量都不为负（与 stock 表 CHECK 约束一致）。 */
    public boolean isValid() {
        return available.signum() >= 0 && locked.signum() >= 0 && committed.signum() >= 0 && defective.signum() >= 0;
    }
}
