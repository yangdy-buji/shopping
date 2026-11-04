package com.yuanyuan.channel.messaging.api;

import java.util.Optional;

/**
 * 消息路由门面：按消息的渠道与配置 {@code shop.messaging.routes.<渠道>} 选出 {@link ChannelProvider} 并发送。
 * 业务模块发信只经本接口（一期调用方为 notification），不依赖具体供应商。
 */
public interface MessageDispatcher {

    /**
     * @throws com.yuanyuan.common.BizException CHANNEL_MESSAGING_NO_PROVIDER：该渠道没有可用供应商（未配置路由且无唯一供应商、
     *     或路由指向未注册的供应商）；以及供应商抛出的业务异常（如 CHANNEL_EMAIL_REJECTED）。临时故障抛 {@link ChannelTemporaryException}
     */
    SendReceipt dispatch(OutboundMessage message);

    /** 该渠道当前路由到的供应商标识；没有可用供应商时为空。 */
    Optional<String> routeOf(MessageChannel channel);
}
