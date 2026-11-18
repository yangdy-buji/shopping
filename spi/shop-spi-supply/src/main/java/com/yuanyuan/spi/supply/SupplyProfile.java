package com.yuanyuan.spi.supply;

import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 货源特有的声明（code、名称、契约版本在 {@code ProviderDescriptor} 里）。{@link #capabilities()} 的名称必须与
 * {@code descriptor().capabilities()} 相同；能力与端口的对应由 {@link SupplyProfileValidator} 校验。
 *
 * @param capabilities 声明的能力
 * @param fulfillmentModes 支持的履约模式（至少一种）
 * @param paymentModes 支持的付款方式（至少一种）
 * @param pushTopics 可推送的事件主题，其余由平台轮询；非空时必须提供 webhook 端口
 * @param webhookAckDeadline 供应商要求的 webhook 应答时限（没有 webhook 时为 {@link Duration#ZERO}）
 */
public record SupplyProfile(
        Set<SupplierCapability> capabilities,
        Set<FulfillmentMode> fulfillmentModes,
        Set<PaymentMode> paymentModes,
        Set<EventTopic> pushTopics,
        Duration webhookAckDeadline) {

    public SupplyProfile {
        capabilities = Models.set(capabilities);
        fulfillmentModes = Models.set(fulfillmentModes);
        paymentModes = Models.set(paymentModes);
        pushTopics = Models.set(pushTopics);
        webhookAckDeadline = webhookAckDeadline == null ? Duration.ZERO : webhookAckDeadline;
    }

    public boolean declares(SupplierCapability capability) {
        return capabilities.contains(capability);
    }

    /** 能力名称（写进 {@code ProviderDescriptor.capabilities}）。 */
    public Set<String> capabilityNames() {
        return capabilities.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
    }
}
