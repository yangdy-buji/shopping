package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/** 交接端口（不经熔断）。 */
public interface HandoverPort {

    /** 每日交接单（USPS ScanForm / 预约揽收）；供应商不支持这批运单时返回空引用，由平台本地生成交接批次。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.LABEL_MS)
    HandoverResult createHandover(CallContext ctx, List<String> providerShipmentIds);
}
