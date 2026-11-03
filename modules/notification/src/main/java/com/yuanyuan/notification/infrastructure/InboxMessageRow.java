package com.yuanyuan.notification.infrastructure;

import java.time.LocalDateTime;

/** inbox_message 行（站内信，V202612222303）。 */
public class InboxMessageRow {
    public Long id;
    public String messageNo;
    public String recipientType;
    public Long recipientId;
    public Long sellerId;
    public String category;
    public String title;
    public String body;
    public String link;
    public String bizType;
    public String bizNo;
    public LocalDateTime readAt;
    public LocalDateTime createdAt;
}
