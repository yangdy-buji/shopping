package com.yuanyuan.channel.payment.application;

import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.channel.payment.infrastructure.PaymentConnectionBindingMapper;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 提供方注册表（设计 ProviderRegistry）：每个 provider code 一个 {@link PaymentSpiAdapter}，经运行时调用支付接入包（payment-stripe、payment-paypal）。
 *
 * <p>平台 SPI 计划 M5 时这里是新旧实现的切换（开关 {@code spi.cutover.payment}）；MC（2026-11-21）删除旧实现 channel-payment-legacy 与开关后，
 * 只剩接入包一条路径。收件箱与补偿在平台侧，不随实现变化。
 */
@Component
class PaymentProviderRegistry {

    private final Map<String, PaymentProvider> providers;

    PaymentProviderRegistry(
            SpiInvoker invoker,
            BizConfigRegistry spiBizConfig,
            SpiConnections spiConnections,
            ObjectProvider<MeterRegistry> meters,
            PaymentConnectionBindingMapper bindingMapper,
            IdGenerator ids,
            Clock clock,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity,
            @Value("${shop.channel.payment.providers:stripe,paypal}") String providers) {
        MeterRegistry registry = meters.getIfAvailable();
        PaymentConnectionResolver resolver = new PaymentConnectionResolver(spiBizConfig, spiConnections, siteIdentity);
        PaymentErrorTranslator errors = new PaymentErrorTranslator(registry);
        PaymentConnectionBindings bindings = new PaymentConnectionBindings(bindingMapper, ids, clock);
        Map<String, PaymentProvider> adapters = new LinkedHashMap<>();
        Arrays.stream(providers.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .forEach(code ->
                        adapters.put(code, new PaymentSpiAdapter(code, invoker, resolver, errors, bindings, registry)));
        this.providers = Map.copyOf(adapters);
        // 熔断启动时就建好（stripe / paypal，默认连接用 code 作名字）：看板与告警从一开始就有数据
        adapters.keySet()
                .forEach(code -> invoker.registerBreaker(
                        com.yuanyuan.spi.payment.PaymentProvider.class, code, resolver.connectionFor(code), ""));
    }

    /** 按 code 取提供方；没有这个 code 为 {@code null}。 */
    PaymentProvider find(String code) {
        return code == null ? null : providers.get(code);
    }

    /** 渠道对象所属的连接（payment 写单据副本）：查绑定表，没有为默认连接。未知 code 为 {@code null}。 */
    String connectionOf(String code, String objectType, String objectId) {
        return find(code) instanceof PaymentSpiAdapter a ? a.connectionOf(objectType, objectId) : null;
    }
}
