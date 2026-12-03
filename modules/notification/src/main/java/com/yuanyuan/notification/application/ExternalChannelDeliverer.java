package com.yuanyuan.notification.application;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 外部渠道（邮件、短信）投递：委托 channel-messaging 的 {@link MessageDispatcher}，由它按 shop.messaging.routes.* 选供应商；
 * 渠道没有可用供应商时抛 CHANNEL_MESSAGING_NO_PROVIDER（发送日志 FAILED）。
 */
@Component
class ExternalChannelDeliverer implements ChannelDeliverer {

    private final MessageDispatcher dispatcher;

    ExternalChannelDeliverer(MessageDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    @Override
    public Set<MessageChannel> channels() {
        return EnumSet.of(MessageChannel.EMAIL, MessageChannel.SMS);
    }

    @Override
    public SendReceipt deliver(Delivery d) {
        return dispatcher.dispatch(new OutboundMessage(
                d.channel(),
                d.address(),
                d.subject(),
                d.body(),
                null,
                d.headers(),
                "MARKETING".equals(d.category()),
                d.bizIdentity(),
                d.messageNo(),
                d.templateCode(),
                d.channel() == MessageChannel.SMS ? d.variables() : java.util.Map.of()));
    }
}
