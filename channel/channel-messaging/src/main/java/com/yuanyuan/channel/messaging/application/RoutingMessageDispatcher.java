package com.yuanyuan.channel.messaging.application;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 路由：启动时按渠道收集全部 {@link ChannelProvider}，按 {@code shop.messaging.routes.<渠道>} 为每个渠道选定一个供应商。
 * <ul>
 *   <li>配置了路由：必须指向该渠道已注册的供应商，否则启动失败（拼错供应商名不应等到发信时才发现）；</li>
 *   <li>未配置路由：该渠道恰好一个供应商时用它；多个时启动失败（须显式选择）；没有供应商时发送抛
 *       CHANNEL_MESSAGING_NO_PROVIDER（如一期的短信），由调用方记 FAILED，不静默丢弃；</li>
 *   <li>同一渠道两个供应商标识相同：启动失败。</li>
 * </ul>
 * 指标 shop_messaging_send_total（标签 channel、provider、outcome = sent / rejected / error / no_provider），不含收件地址与正文。
 */
class RoutingMessageDispatcher implements MessageDispatcher {

    private static final Logger log = LoggerFactory.getLogger(RoutingMessageDispatcher.class);

    static final String METRIC = "shop_messaging_send";

    private final Map<MessageChannel, ChannelProvider> routes = new EnumMap<>(MessageChannel.class);
    private final MeterRegistry meters;

    /**
     * @param providers 全部已注册的供应商
     * @param configuredRoutes 渠道 → 供应商标识（来自配置，空白视为未配置）
     * @param meters 指标注册表，可为空（不计数）
     */
    RoutingMessageDispatcher(
            Collection<ChannelProvider> providers, Map<MessageChannel, String> configuredRoutes, MeterRegistry meters) {
        this.meters = meters;
        Map<MessageChannel, Map<String, ChannelProvider>> byChannel = new EnumMap<>(MessageChannel.class);
        for (ChannelProvider p : providers) {
            Map<String, ChannelProvider> codes = byChannel.computeIfAbsent(p.channel(), c -> new LinkedHashMap<>());
            if (codes.putIfAbsent(p.code(), p) != null) {
                throw new IllegalStateException(
                        "duplicate message channel provider: channel=" + p.channel() + ", code=" + p.code());
            }
        }
        for (MessageChannel channel : MessageChannel.values()) {
            Map<String, ChannelProvider> codes = byChannel.getOrDefault(channel, Map.of());
            String route = configuredRoutes.get(channel);
            if (route != null && !route.isBlank()) {
                ChannelProvider p = codes.get(route.trim());
                if (p == null) {
                    throw new IllegalStateException("shop.messaging.routes." + channel.key() + "=" + route
                            + " but registered providers are " + codes.keySet());
                }
                routes.put(channel, p);
            } else if (codes.size() == 1) {
                routes.put(channel, codes.values().iterator().next());
            } else if (codes.size() > 1) {
                throw new IllegalStateException(
                        "shop.messaging.routes." + channel.key() + " must choose one of " + codes.keySet());
            }
        }
        routes.forEach((c, p) -> log.info("message channel route: {} -> {}", c.key(), p.code()));
    }

    @Override
    public SendReceipt dispatch(OutboundMessage message) {
        MessageChannel channel = message.channel();
        ChannelProvider p = routes.get(channel);
        if (p == null) {
            count(channel, "none", "no_provider");
            log.warn("no message channel provider: channel={}", channel.key());
            throw new BizException(
                    MessagingError.CHANNEL_MESSAGING_NO_PROVIDER,
                    MessageText.variant(MessagingError.CHANNEL_MESSAGING_NO_PROVIDER, "channel", channel.key()));
        }
        OutboundMessage effective = adapt(message, p.capabilities());
        try {
            SendReceipt r = p.send(effective);
            count(channel, p.code(), "sent");
            return r;
        } catch (BizException e) {
            count(channel, p.code(), "rejected");
            throw e;
        } catch (RuntimeException e) {
            count(channel, p.code(), "error");
            throw e;
        }
    }

    @Override
    public Optional<String> routeOf(MessageChannel channel) {
        return Optional.ofNullable(routes.get(channel)).map(ChannelProvider::code);
    }

    /** 去掉供应商不支持的部分（主题、HTML），供应商实现不必各自判断。 */
    private static OutboundMessage adapt(OutboundMessage m, ChannelProvider.Capabilities caps) {
        String subject = caps.subject() ? m.subject() : null;
        String html = caps.html() ? m.htmlBody() : null;
        if (subject == m.subject() && html == m.htmlBody()) {
            return m;
        }
        return new OutboundMessage(
                m.channel(),
                m.to(),
                subject,
                m.textBody(),
                html,
                m.headers(),
                m.promotional(),
                m.bizIdentity(),
                m.messageNo(),
                m.templateCode(),
                m.templateParams());
    }

    private void count(MessageChannel channel, String provider, String outcome) {
        if (meters != null) {
            meters.counter(
                            METRIC,
                            List.of(
                                    Tag.of("channel", channel.key()),
                                    Tag.of("provider", provider),
                                    Tag.of("outcome", outcome)))
                    .increment();
        }
    }
}
