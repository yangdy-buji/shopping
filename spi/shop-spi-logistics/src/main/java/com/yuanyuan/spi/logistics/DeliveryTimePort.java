package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.util.Optional;

/**
 * 预计送达端口（契约 1.4，cn-#126；{@link ShippingCapability#DELIVERY_TIME}）：按寄件市、收件市与揽收时间查承运商给出的预计送达时间。
 *
 * <p>买家在等页面，包内要用短超时、不重试；平台把任何异常与空结果都当作“没有预计”，回退到自己的时效表，不影响下单。单独一个熔断分组
 * {@code eta}，不影响同一提供方的面单与轨迹。
 */
public interface DeliveryTimePort {

    /** 预计送达；承运商没有该流向、该产品或返回的时间无法识别时为空，渠道故障抛 {@code SpiException}。 */
    @SpiOperation(breaker = true, breakerGroup = "eta", timeoutMs = ShippingTimeouts.DELIVERY_TIME_MS)
    Optional<DeliveryTime> estimate(CallContext ctx, DeliveryTimeRequest request);
}
