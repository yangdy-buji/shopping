package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/** 轨迹端口（不经熔断）。承运商码为标准码，{@code OTHER} 或空表示由供应商识别。 */
public interface TrackingPort {

    /** 订阅非本平台购买的运单（买家自寄退货、商家配送）；幂等。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.QUERY_MS)
    void subscribe(CallContext ctx, String carrierCode, String trackingNo);

    /** 兜底查询：只返回标准化轨迹（按时间升序）。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.QUERY_MS)
    List<TrackingEvent> query(CallContext ctx, String carrierCode, String trackingNo);
}
