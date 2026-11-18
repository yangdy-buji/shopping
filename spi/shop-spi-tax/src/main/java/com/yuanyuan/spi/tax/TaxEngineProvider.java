package com.yuanyuan.spi.tax;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;

/**
 * 税务引擎提供方（Stripe Tax……）。按能力拆成端口（SPI 规范页「能力提供方的统一外形」）：计算端口必备；能把计算提交为税务交易并冲回的引擎提供
 * {@link #transactions()}。声明的 {@link TaxCapability} 必须与提供的端口一致（TCK 校验）。
 *
 * <p>端口方法以 {@code CallContext} 为首参：连接、凭证、合并后的参数都从这里取，包不自己读配置与环境变量。{@code health} 只看本连接的凭证与参数是否齐全，
 * 不访问外部系统。
 */
@SpiContract(capability = "tax", version = "1.0")
public interface TaxEngineProvider extends CapabilityProvider {

    /** 计税（一次一个分组，一个发货地）。 */
    CalculationPort calculations();

    /** 税务交易：把计算提交为交易（供申报）、整笔或部分冲回、读交易行。只能估算的引擎返回空。 */
    Optional<TransactionPort> transactions();
}
