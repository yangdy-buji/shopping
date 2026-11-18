package com.yuanyuan.channel.payment.application;

import com.yuanyuan.bmf.config.BizConfigRegistry;
import com.yuanyuan.channel.payment.domain.LegacyImpl;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.channel.payment.infrastructure.PaymentConnectionBindingMapper;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 新旧实现切换（平台 SPI 计划 M5 步骤 7）：每次取提供方都读功能开关 {@code spi.cutover.payment}（{@code DbFeatureFlags} 缓存 30 秒）——
 * 打开走 {@link PaymentSpiAdapter}（接入包），关闭或没有这一行走带 {@link LegacyImpl} 的旧实现（channel-payment-legacy，仍套着旧熔断）。
 *
 * <p>切换安全的前提：两套用同一个 provider code、同一个外部账号（{@link PaymentCutoverConsistencyCheck}）、同样的幂等键与请求形态（线格式对比测试），
 * 收件箱与补偿在平台侧。在途支付 / 退款可以由另一套接着处理：同一 PaymentIntent / PayPal 订单、同一幂等键，渠道侧去重。
 */
@Component
class PaymentCutoverRouter {

    static final String FLAG = "spi.cutover.payment";

    private final FeatureFlags flags;
    private final Map<String, PaymentProvider> legacy;
    private final Map<String, PaymentProvider> spi;
    private final PaymentConnectionResolver resolver;

    PaymentCutoverRouter(
            FeatureFlags flags,
            @LegacyImpl ObjectProvider<PaymentProvider> legacy,
            SpiInvoker invoker,
            BizConfigRegistry spiBizConfig,
            SpiConnections spiConnections,
            ObjectProvider<MeterRegistry> meters,
            PaymentConnectionBindingMapper bindingMapper,
            IdGenerator ids,
            Clock clock,
            @Value("${shop.biz.site-identity:vsmall.2c}") String siteIdentity,
            @Value("${shop.channel.payment.providers:stripe,paypal}") String providers) {
        this.flags = flags;
        this.legacy = legacy.orderedStream()
                .collect(Collectors.toMap(PaymentProvider::code, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        MeterRegistry registry = meters.getIfAvailable();
        PaymentConnectionResolver resolver = new PaymentConnectionResolver(spiBizConfig, spiConnections, siteIdentity);
        PaymentErrorTranslator errors = new PaymentErrorTranslator(registry);
        PaymentConnectionBindings bindings = new PaymentConnectionBindings(bindingMapper, ids, clock);
        this.resolver = resolver;
        Map<String, PaymentProvider> adapters = new LinkedHashMap<>();
        Arrays.stream(providers.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .forEach(code ->
                        adapters.put(code, new PaymentSpiAdapter(code, invoker, resolver, errors, bindings, registry)));
        this.spi = Map.copyOf(adapters);
        // 新路径的熔断启动时就建好（stripe / paypal，默认连接用 code 作名字）：看板与告警从一开始就有数据（旧实现的熔断已改名 *-legacy）
        adapters.keySet()
                .forEach(code -> invoker.registerBreaker(
                        com.yuanyuan.spi.payment.PaymentProvider.class, code, resolver.connectionFor(code), ""));
    }

    /** 新实现是否生效（开关为 1）。 */
    boolean spiActive() {
        return flags.isOn(FLAG);
    }

    /** 按开关取提供方；没有这个 code 为 {@code null}。 */
    PaymentProvider find(String code) {
        if (code == null) {
            return null;
        }
        return (spiActive() ? spi : legacy).get(code);
    }

    /**
     * 渠道对象所属的连接（payment 写单据副本）：新实现查绑定表（没有为默认连接）；旧实现只有一个账号，即默认连接。未知 code 为 {@code null}。
     */
    String connectionOf(String code, String objectType, String objectId) {
        if (code == null || !codes().contains(code)) {
            return null;
        }
        if (spiActive() && spi.get(code) instanceof PaymentSpiAdapter a) {
            return a.connectionOf(objectType, objectId);
        }
        return resolver.defaultConnection(code);
    }

    /** 两套实现都认的 code。 */
    Set<String> codes() {
        Set<String> out = new LinkedHashSet<>(spi.keySet());
        out.addAll(legacy.keySet());
        return out;
    }

    /** 测试与核对用：指定实现。 */
    PaymentProvider legacy(String code) {
        return legacy.get(code);
    }

    PaymentProvider spi(String code) {
        return spi.get(code);
    }
}
