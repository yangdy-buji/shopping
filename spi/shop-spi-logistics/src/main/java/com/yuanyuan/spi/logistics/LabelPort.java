package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/**
 * 面单端口。供应商不支持幂等键时（EasyPost），平台在购买前登记本次的供应商运单（EasyPost 的报价引用为 {@code shp_…|rate_…}，平台取竖线前一段），重试前先 {@link #findPurchased} 查上次是否
 * 已买到——所以查已购不经熔断，出错必须抛异常，只有「确实没有买到」才返回空。
 */
public interface LabelPort {

    /**
     * 购买面单（正向或退货）。被拒（余额、地址、承运商、无报价）是业务结果 {@link ShipmentOutcome.Rejected}；超时与 5xx 抛
     * {@code UNKNOWN_OUTCOME}（可能已经买到，由平台查已购），连不上抛 {@code RETRYABLE}。
     */
    @SpiOperation(breaker = true, timeoutMs = ShippingTimeouts.LABEL_MS)
    ShipmentOutcome createShipment(CallContext ctx, CreateShipmentRequest request);

    /** 查上次登记的运单是否已买到面单；确实没有（未购买或不存在）为空，其余失败抛异常。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.LABEL_MS)
    Optional<PurchasedLabel> findPurchased(CallContext ctx, String providerShipmentId);

    /** 服务端下载面单文件（合并打印）：面单含收件地址，只返回字节。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.QUERY_MS)
    byte[] downloadLabel(CallContext ctx, String labelUrl);

    /** 作废面单并申请退费；结果可能异步（SUBMITTED），最终结果经 webhook。 */
    @SpiOperation(timeoutMs = ShippingTimeouts.LABEL_MS)
    VoidResult voidShipment(CallContext ctx, String providerShipmentId);
}
