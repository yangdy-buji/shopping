package com.yuanyuan.spi.supply;

import java.time.Instant;

/**
 * 某变体在某个供应商仓的可用库存。
 *
 * @param sourceVariantId 变体 id
 * @param warehouseCode 供应商仓或地区代码（只有一个仓时为空串）
 * @param available 可用数量（件，≥ 0）
 * @param observedAt 供应商给出的时间（未知时取调用时间）；平台丢弃比已采纳的更早的观测
 */
public record StockLevel(String sourceVariantId, String warehouseCode, long available, Instant observedAt) {

    public StockLevel {
        Models.text(sourceVariantId, "stock.sourceVariantId");
        warehouseCode = Models.orEmpty(warehouseCode);
        if (available < 0) {
            throw Models.invalid("stock.available must not be negative");
        }
        Models.required(observedAt, "stock.observedAt");
    }
}
