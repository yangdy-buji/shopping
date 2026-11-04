package com.yuanyuan.notification.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("notification_template")
public class NotificationTemplateRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String templateCode;
    public String channel;
    public String locale;
    public String category;
    public String subject;
    public String body;
    public Integer version;
    public String status;
    public Long updatedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
