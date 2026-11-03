package com.yuanyuan.channel.messaging.application;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 消息渠道装配：收集全部 ChannelProvider，路由读 shop.messaging.routes.{email|sms|inbox}（修改后重启生效）。 */
@Configuration(proxyBeanMethods = false)
class MessagingConfiguration {

    static final String ROUTE_PREFIX = "shop.messaging.routes.";

    @Bean
    MessageDispatcher messageDispatcher(
            List<ChannelProvider> providers, Environment env, ObjectProvider<MeterRegistry> meters) {
        Map<MessageChannel, String> routes = new EnumMap<>(MessageChannel.class);
        for (MessageChannel c : MessageChannel.values()) {
            String v = env.getProperty(ROUTE_PREFIX + c.key());
            if (v != null) {
                routes.put(c, v);
            }
        }
        return new RoutingMessageDispatcher(providers, routes, meters.getIfAvailable());
    }
}
