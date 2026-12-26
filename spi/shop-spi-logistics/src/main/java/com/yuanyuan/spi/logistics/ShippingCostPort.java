package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/**
 * 实际运费端口（契约 1.4，cn-#126；{@link ShippingCapability#SHIPPING_COST}）：按运单号查承运商对寄件方计的费用与计费重量。
 * 只查本提供方打的面单。后台任务用，不经熔断。
 */
public interface ShippingCostPort {

    /** 实际运费；承运商还没有计费（未揽收、清单未出）时为空，由平台以后再查；渠道故障抛 {@code SpiException}。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.QUERY_MS)
    Optional<ShippingCost> query(CallContext ctx, String carrierCode, String trackingNo);
}
