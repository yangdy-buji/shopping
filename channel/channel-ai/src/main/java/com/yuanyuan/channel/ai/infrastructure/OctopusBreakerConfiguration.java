package com.yuanyuan.channel.ai.infrastructure;

import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 给 Octopus 调用装上渠道熔断（全局 review 2026-12-19 R-02）。参数 {@code shop.channel.breaker.octopus.*}，缺省同其他渠道
 * （1 分钟窗口、失败率 50%、至少 10 次、打开 30 秒、半开试探 3 次）；{@code enabled=false} 关闭。
 */
@Configuration(proxyBeanMethods = false)
class OctopusBreakerConfiguration {

    @Bean
    SmartInitializingSingleton octopusBreaker(
            ObjectProvider<OctopusCompletionClient> client,
            Environment environment,
            ObjectProvider<MeterRegistry> meters) {
        return () -> client.ifAvailable(c -> c.useBreaker(new ChannelCircuitBreaker(
                OctopusCompletionClient.BREAKER_CHANNEL,
                ChannelCircuitBreaker.Settings.from(environment, OctopusCompletionClient.BREAKER_CHANNEL),
                OctopusCompletionClient::outage,
                OctopusCompletionClient::breakerOpen,
                meters.getIfAvailable())));
    }
}
