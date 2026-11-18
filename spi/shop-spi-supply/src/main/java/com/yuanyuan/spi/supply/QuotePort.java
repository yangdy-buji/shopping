package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/** 运费试算（{@link SupplierCapability#FREIGHT_QUOTE}）。 */
public interface QuotePort {

    /** 可用的物流方式与报价；没有可达方式时返回空表。 */
    @SpiOperation(breaker = true, breakerGroup = "sync", timeoutMs = SupplyTimeouts.QUERY_MS)
    List<ShippingQuote> quoteShipping(CallContext ctx, QuoteRequest request);
}
