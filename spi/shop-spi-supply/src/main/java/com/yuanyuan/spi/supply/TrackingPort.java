package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;

/** 物流追踪（供应商侧的轨迹；平台也可以按承运商编码走自己的物流渠道追踪）。 */
public interface TrackingPort {

    /** 查一个运单；供应商不认识的运单号抛 {@code INVALID_REQUEST}（{@link SupplyReasons#NOT_FOUND}）。 */
    @SpiOperation(timeoutMs = SupplyTimeouts.QUERY_MS)
    TrackingView track(CallContext ctx, SupplierOrderRef ref, String trackingNo);
}
