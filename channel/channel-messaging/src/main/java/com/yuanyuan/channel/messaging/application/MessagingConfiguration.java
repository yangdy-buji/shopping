package com.yuanyuan.channel.messaging.application;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import com.yuanyuan.channel.messaging.infrastructure.xs.XsEmailClient;
import com.yuanyuan.spi.runtime.EffectiveConfig;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.config.SpiConnections;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 消息渠道装配：路由读 shop.messaging.routes.{email|sms|inbox}（修改后重启生效）。供应商来自两处（平台 SPI 计划 M1）：
 *
 * <ul>
 *   <li>Spring 里的 {@link ChannelProvider} bean：只剩测试替身（如集成测试的 {@code capture}）；
 *   <li>接入包：路由指向的 code 没有同名 bean 时，按站点身份 {@code shop.biz.site-identity} 身份链上
 *       {@code capabilities.messaging.providers} 的绑定建一个 {@link MessagingSpiAdapter}（一期 {@code smtp}，包 {@code messaging-smtp}）。
 *       既不是 bean、也没有绑定的路由：启动失败（同迁移前「指向未注册的供应商启动失败」）。是否绑定按配置判断，不按包当时是否已加载：
 *       包可以在运行中被停用、重新启用，停用期间发送抛临时故障、按通知的重投补发。
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class MessagingConfiguration {

    static final String ROUTE_PREFIX = "shop.messaging.routes.";

    /** 契约 {@code MessagingProvider} 的能力名（{@code @SpiContract(capability)}）。 */
    static final String BINDING_PATH = "capabilities.messaging.providers";

    @Bean
    MessageDispatcher messageDispatcher(
            ObjectProvider<ChannelProvider> beans,
            Environment env,
            ObjectProvider<MeterRegistry> meters,
            ObjectProvider<SpiInvoker> spi,
            ObjectProvider<SpiConnections> connections,
            ObjectProvider<XsEmailClient> xs) {
        B2bMailConnectionCheck.verify(env);
        // 迁移后生产里没有 ChannelProvider bean（只有测试替身），空集合不能直接按 List 注入
        List<ChannelProvider> providers = beans.orderedStream().toList();
        Map<MessageChannel, String> routes = new EnumMap<>(MessageChannel.class);
        for (MessageChannel c : MessageChannel.values()) {
            String v = env.getProperty(ROUTE_PREFIX + c.key());
            if (v != null) {
                routes.put(c, v);
            }
        }
        String site = env.getProperty("shop.biz.site-identity", "vsmall.2c");
        List<ChannelProvider> all = new ArrayList<>(providers);
        routes.forEach((channel, route) -> {
            String code = route.trim();
            if (code.isEmpty() || channel == MessageChannel.INBOX || hasBean(providers, channel, code)) {
                return;
            }
            SpiInvoker invoker = spi.getIfAvailable();
            Set<String> bound = invoker == null ? Set.of() : boundCodes(invoker, site);
            if (!bound.contains(code)) {
                throw new IllegalStateException(ROUTE_PREFIX + channel.key() + "=" + code
                        + " but no ChannelProvider bean has this code and it is not bound under " + BINDING_PATH
                        + " along the identity chain of " + site + " (bound: " + bound + ")");
            }
            SpiConnections registered = connections.getIfAvailable();
            all.add(new MessagingSpiAdapter(
                    invoker,
                    channel,
                    code,
                    site,
                    id -> registered == null ? Optional.empty() : registered.find(id),
                    xs.getIfAvailable()));
        });
        return new RoutingMessageDispatcher(all, routes, meters.getIfAvailable());
    }

    private static boolean hasBean(List<ChannelProvider> providers, MessageChannel channel, String code) {
        return providers.stream()
                .anyMatch(p -> p.channel() == channel && p.code().equals(code));
    }

    /** 站点身份合并后的消息绑定（沿身份链继承，一期写在根身份 {@code 2c}）。 */
    static Set<String> boundCodes(SpiInvoker invoker, String identity) {
        return invoker.effectiveConfig(identity).stream()
                .filter(e -> e.path().equals(BINDING_PATH))
                .map(EffectiveConfig.Entry::value)
                .flatMap(v -> Arrays.stream(v.split(",")))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }
}
