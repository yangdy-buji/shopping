package com.yuanyuan.notification.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("notification_send_log")
public class SendLogRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String messageNo;
    public String eventId;
    public String templateCode;
    public Integer templateVersion;
    public String templateLocale;
    public String channel;
    public String recipientType;
    public Long recipientId;
    public String addressHash;
    public String status;
    public String provider;
    public String providerMsgId;
    public String errorCode;
    public Integer retryCount;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
