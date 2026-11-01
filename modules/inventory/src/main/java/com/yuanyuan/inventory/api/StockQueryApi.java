package com.yuanyuan.inventory.api;

import java.math.BigDecimal;
import java.util.List;

/**
 * 库存只读汇总（库存与仓储“服务接口”StockApi.batchGetStock）：供商品上架前置条件、详情、搜索、购物车使用。
 * 预占 / 扣减 / 释放 / 回补等写接口在 {@code StockApi}。服务类 offer 不在结果中。
 */
public interface StockQueryApi {

    List<OfferStockView> batchGetStock(List<Long> offerIds);

    record WarehouseStockView(
            long warehouseId,
            String warehouseCode,
            BigDecimal available,
            BigDecimal locked,
            BigDecimal committed,
            BigDecimal defective,
            BigDecimal safetyStock) {}

    /** inStock：任一可用仓的可售量（available − safetyStock）大于 0。 */
    record OfferStockView(
            long offerId,
            long productId,
            BigDecimal totalAvailable,
            BigDecimal totalLocked,
            boolean inStock,
            List<WarehouseStockView> byWarehouse) {}
}
