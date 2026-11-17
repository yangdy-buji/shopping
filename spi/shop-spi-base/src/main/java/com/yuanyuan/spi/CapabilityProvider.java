package com.yuanyuan.spi;

/**
 * 所有能力提供方（支付、物流、货源、热度来源、社媒发布、AI 模型……）的统一外形：描述与健康检查。各能力的入口接口继承本接口，并用
 * {@link SpiContract} 声明能力名与契约版本。
 */
public interface CapabilityProvider {

    /** code、名称、契约版本、声明的能力。 */
    ProviderDescriptor descriptor();

    HealthStatus health(CallContext ctx);
}
