package com.yuanyuan.spi.support;

import java.time.Instant;
import java.util.Objects;

/**
 * 标准化后的 webhook。
 *
 * @param channelEventId 工具侧事件 id（平台收件箱按「提供方 + 事件 id」去重）
 * @param rawType 工具侧原始事件类型
 * @param eventType TICKET_CREATED / MESSAGE_CREATED / TICKET_CLOSED；不关心的事件为 {@code null}
 * @param customerEmail 明文邮箱，平台只用于计算哈希，不进事件与日志（toString 掩码）
 * @param occurredAt 工具侧发生时间；工具没给或不合法时为收到的时间
 */
public record ParsedTicketWebhook(
        String channelEventId,
        String rawType,
        String eventType,
        String ticketId,
        String messageId,
        String customerEmail,
        String buyerToken,
        String orderNo,
        boolean fromAgent,
        Instant occurredAt) {

    public ParsedTicketWebhook {
        Objects.requireNonNull(channelEventId, "channelEventId");
        Objects.requireNonNull(rawType, "rawType");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    @Override
    public String toString() {
        return "ParsedTicketWebhook[channelEventId=" + channelEventId + ", eventType=" + eventType + ", ticketId="
                + ticketId + ", customerEmail=***]";
    }
}
