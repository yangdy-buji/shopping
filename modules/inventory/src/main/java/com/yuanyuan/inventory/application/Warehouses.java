package com.yuanyuan.inventory.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi.WarehouseBrief;
import com.yuanyuan.inventory.infrastructure.WarehouseMapper;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 仓库主数据读取（一期单仓：商家的 PLATFORM 默认仓即唯一候选仓）。 */
@Component
class Warehouses {

    private final WarehouseMapper warehouses;

    Warehouses(WarehouseMapper warehouses) {
        this.warehouses = warehouses;
    }

    /** 默认仓；未配置返回 null。 */
    WarehouseRow defaultFor(long sellerId) {
        return warehouses.findDefault(sellerId);
    }

    /** 商家名下的仓库，不存在或不属于该商家抛 INV_WAREHOUSE_NOT_FOUND。 */
    WarehouseRow ofSeller(long sellerId, long warehouseId) {
        WarehouseRow w = warehouses.selectById(warehouseId);
        if (w == null || w.sellerId != sellerId || Boolean.TRUE.equals(w.deleted)) {
            throw new BizException(InventoryError.INV_WAREHOUSE_NOT_FOUND);
        }
        return w;
    }

    /** 按 id 读取并缓存在调用方的 map 中（一次请求内多次引用同一仓）。 */
    WarehouseRow cached(Map<Long, WarehouseRow> cache, long warehouseId) {
        return cache.computeIfAbsent(warehouseId, warehouses::selectById);
    }

    Map<Long, WarehouseRow> newCache() {
        return new HashMap<>();
    }

    static WarehouseBrief brief(WarehouseRow w) {
        return new WarehouseBrief(
                w.id,
                w.code,
                w.postalCode,
                w.state,
                w.timezone,
                w.cutoffTime,
                w.handlingDays == null ? 1 : w.handlingDays,
                w.type);
    }
}
