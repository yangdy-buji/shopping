package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.SpiContract;
import java.util.Optional;
import java.util.Set;

/**
 * 物流供应商（EasyPost……）。按能力拆成端口（SPI 规范页「能力提供方的统一外形」）：webhook 端口必备，其余可选；声明的
 * {@link ShippingCapability} 必须与提供的端口一致（TCK {@code ShippingProviderTck} 校验）。
 *
 * <p>端口方法以 {@code CallContext} 为首参：连接、凭证、合并后的参数（含平台下发的承运商映射）都从这里取，包不自己读配置、环境变量与数据库。
 * {@code health} 只看本连接的凭证是否齐全，不访问外部系统。
 *
 * <p>熔断写在方法上（{@code @SpiOperation}）：只有比价与购买面单经过默认熔断（熔断名 = 提供方 code），地址校验单独一个分组 {@code address}
 * （熔断名 {@code <code>-address}），预计送达单独一个分组 {@code eta}（{@code <code>-eta}）；查已购、下载面单、作废、轨迹、交接、实际运费、webhook 不经熔断（查已购是防重复买面单的唯一出路）。
 */
@SpiContract(capability = "logistics", version = "1.4")
public interface ShippingProvider extends CapabilityProvider {

    /** 可用的承运商（标准承运商码，如 USPS、UPS）；不访问外部系统。 */
    Set<String> carriers();

    /** 比价（{@link ShippingCapability#RATE}）。 */
    Optional<RatePort> rates();

    /** 面单：购买、查已购、下载、作废（{@link ShippingCapability#LABEL}、{@link ShippingCapability#RETURN_LABEL}、{@link ShippingCapability#VOID}）。 */
    Optional<LabelPort> labels();

    /** 轨迹订阅与查询（{@link ShippingCapability#TRACKING}）。 */
    Optional<TrackingPort> tracking();

    /** 交接单（{@link ShippingCapability#HANDOVER}）。 */
    Optional<HandoverPort> handover();

    /** 地址校验（{@link ShippingCapability#ADDRESS}）。 */
    Optional<AddressVerificationPort> addresses();

    /** 预计送达（{@link ShippingCapability#DELIVERY_TIME}，契约 1.4，cn-#126）；缺省不提供。 */
    default Optional<DeliveryTimePort> deliveryTimes() {
        return Optional.empty();
    }

    /** 实际运费（{@link ShippingCapability#SHIPPING_COST}，契约 1.4，cn-#126）；缺省不提供。 */
    default Optional<ShippingCostPort> costs() {
        return Optional.empty();
    }

    /** 入站 webhook：验签与标准化（必备；推送轨迹的供应商另声明 {@link ShippingCapability#TRACKING_PUSH}）。 */
    WebhookPort webhooks();
}
