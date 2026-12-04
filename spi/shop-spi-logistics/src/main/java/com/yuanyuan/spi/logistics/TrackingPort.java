package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.List;

/**
 * 轨迹端口（不经熔断）。承运商码为标准码，{@code OTHER} 或空表示由供应商识别。
 *
 * <p>契约 1.2（cn-#49）：带 {@link TrackingHint} 的重载，缺省忽略提示、调用不带提示的方法；需要提示的供应商（快递鸟查顺丰）覆写它们。平台调用带提示的重载。
 */
public interface TrackingPort {

    /** 订阅非本平台购买的运单（买家自寄退货、商家配送）；幂等。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.QUERY_MS)
    void subscribe(CallContext ctx, String carrierCode, String trackingNo);

    /** 兜底查询：只返回标准化轨迹（按时间升序）。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.QUERY_MS)
    List<TrackingEvent> query(CallContext ctx, String carrierCode, String trackingNo);

    /** 同 {@link #subscribe(CallContext, String, String)}，带可选提示（契约 1.2）。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.QUERY_MS)
    default void subscribe(CallContext ctx, String carrierCode, String trackingNo, TrackingHint hint) {
        subscribe(ctx, carrierCode, trackingNo);
    }

    /** 同 {@link #query(CallContext, String, String)}，带可选提示（契约 1.2）。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.QUERY_MS)
    default List<TrackingEvent> query(CallContext ctx, String carrierCode, String trackingNo, TrackingHint hint) {
        return query(ctx, carrierCode, trackingNo);
    }
}
