package com.yuanyuan.spi.support;

import java.time.Instant;

/** 工具里的会话快照。{@code customerEmail} / {@code customerName} 是明文个人信息，toString 掩码。 */
public record TicketSnapshot(
        String ticketId,
        String status,
        String subject,
        String customerEmail,
        String customerName,
        Instant createdAt,
        Instant firstAgentReplyAt) {

    @Override
    public String toString() {
        return "TicketSnapshot[ticketId=" + ticketId + ", status=" + status + ", customerEmail=***, customerName=***]";
    }
}
