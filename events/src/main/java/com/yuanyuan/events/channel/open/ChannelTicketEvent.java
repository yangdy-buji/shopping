package com.yuanyuan.events.channel.open;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 外部客服工具 webhook 标准化事件（ticket.created / message.created / ticket.closed）：channel-open 验签、写 open_webhook_inbox 后同事务发布，cs 是唯一消费方（调 onTicketEvent 建立或绑定工单）。
 * 不带客户邮箱等明文个人信息（只带邮箱哈希；cs 需要时经 channel-open fetchTicket 取，变更 #20）。bizNo = provider:ticketId。
 *
 * @param provider GORGIAS / ZENDESK / stub
 * @param eventType TICKET_CREATED / MESSAGE_CREATED / TICKET_CLOSED
 * @param buyerToken 买家端“联系客服”带上的签名令牌，可空（不含个人信息）
 */
public record ChannelTicketEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String eventType,
        String ticketId,
        String messageId,
        String customerEmailHash,
        String buyerToken,
        String orderNo,
        boolean fromAgent,
        Instant ticketOccurredAt,
        long inboxId,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 渠道层不识别业务身份（orderNo 由外部客服工具给出、可能为空），业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #74）；紧凑构造器把 null 归一为空串。 */
    public ChannelTicketEvent {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
