package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/** 实时库存（{@link SupplierCapability#STOCK_QUERY}）。 */
public interface InventoryPort {

    /** 查若干变体的库存；未知的变体不出现在结果里，同一变体可有多个仓。 */
    @SpiOperation(breaker = true, breakerGroup = "sync", timeoutMs = SupplyTimeouts.BATCH_MS)
    List<StockLevel> queryStock(CallContext ctx, List<String> sourceVariantIds);
}
