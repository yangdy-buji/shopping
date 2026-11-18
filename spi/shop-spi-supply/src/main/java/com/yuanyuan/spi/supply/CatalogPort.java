package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;
import java.util.Optional;

/** 目录（{@link SupplierCapability#CATALOG_SEARCH}）。同步类调用单独一组熔断（{@code sync}），不影响下单。 */
public interface CatalogPort {

    @SpiOperation(breaker = true, breakerGroup = "sync", timeoutMs = SupplyTimeouts.BATCH_MS)
    List<SourceCategory> categories(CallContext ctx);

    @SpiOperation(breaker = true, breakerGroup = "sync", timeoutMs = SupplyTimeouts.BATCH_MS)
    CatalogPage search(CallContext ctx, CatalogQuery query);

    /** 商品详情（含变体）；不存在或已下架返回空。 */
    @SpiOperation(breaker = true, breakerGroup = "sync", timeoutMs = SupplyTimeouts.QUERY_MS)
    Optional<SourceProduct> getProduct(CallContext ctx, String sourceProductId);
}
