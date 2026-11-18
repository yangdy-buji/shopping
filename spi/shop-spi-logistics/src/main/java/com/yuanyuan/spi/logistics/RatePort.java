package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/** 比价端口。 */
public interface RatePort {

    /**
     * 按包裹尺寸重量询价；只返回 {@link ShipmentDraft#candidateServices()} 里的服务（为空不限），按价格升序。{@link RateQuote#rateId()} 是不透明的
     * 报价引用，购买时原样带回。地址或承运商问题使请求被拒时抛 {@code BUSINESS_REJECTED}（原因码 {@link ShippingReasons}，不计入熔断）。
     */
    @SpiOperation(breaker = true, timeoutMs = ShippingTimeouts.LABEL_MS)
    List<RateQuote> quote(CallContext ctx, ShipmentDraft draft);
}
