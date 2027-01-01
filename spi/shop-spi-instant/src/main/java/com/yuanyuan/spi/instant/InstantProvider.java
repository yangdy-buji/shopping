package com.yuanyuan.spi.instant;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;

/**
 * 同城即时配送服务商（快递鸟即时配送，以后可直连达达、顺丰同城……）。按能力拆成端口（SPI 规范页「能力提供方的统一外形」）：配送端口必备；能推送骑手状态的提供
 * {@link #callbacks()}。声明的 {@link InstantCapability} 必须与提供的端口一致（TCK 校验）。
 *
 * <p>端口方法以 {@code CallContext} 为首参：连接、凭证、合并后的参数都从这里取，包不自己读配置与环境变量。{@code health} 只看本连接的凭证与参数是否齐全，
 * 不访问外部系统。
 */
@SpiContract(capability = "instant", version = "1.0")
public interface InstantProvider extends CapabilityProvider {

    /** 询价、下单、取消、查单。 */
    DeliveryPort deliveries();

    /** 骑手状态推送的验签与解析；不推送的返回空（平台靠查单轮询）。 */
    default Optional<CallbackPort> callbacks() {
        return Optional.empty();
    }
}
