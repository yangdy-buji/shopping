package com.yuanyuan.cs.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.cs.api.CsIntegrationApi;
import com.yuanyuan.events.channel.open.ChannelTicketEvent;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 外部客服工具入站（变更 iteration-3 #20）：channel-open 验签、写收件箱后发布 ChannelTicketEvent，本监听器按 eventId 去重后调 onTicketEvent。
 * 监听器自带新事务；同一外部事件的重复投递已在收件箱（provider + channel_event_id）去重。
 */
@Component
class TicketEventListener {

    private final ConsumedEventGuard guard;
    private final CsIntegrationApi integration;

    TicketEventListener(ConsumedEventGuard guard, CsIntegrationApi integration) {
        this.guard = guard;
        this.integration = integration;
    }

    @ApplicationModuleListener
    void on(ChannelTicketEvent e) {
        if (!guard.firstTime(e.eventId(), "cs.ticketEvent")) {
            return;
        }
        integration.onTicketEvent(new CsIntegrationApi.ExternalTicketEvent(
                e.provider(),
                e.channelEventId(),
                e.eventType(),
                e.ticketId(),
                e.messageId(),
                e.customerEmailHash(),
                e.buyerToken(),
                e.orderNo(),
                e.ticketOccurredAt(),
                e.fromAgent()));
    }
}
