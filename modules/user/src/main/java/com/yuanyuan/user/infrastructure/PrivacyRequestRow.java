package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("privacy_request")
public class PrivacyRequestRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String requestNo;
    public String requestId;

    @com.baomidou.mybatisplus.annotation.TableField("`type`")
    public String type;

    public Long subjectUserId;
    public String subjectEmailHash;
    public String subjectVisitorId;
    public String jurisdiction;
    public String channel;
    public String verificationStatus;
    public String status;
    public LocalDateTime receivedAt;
    public LocalDateTime dueAt;
    public LocalDateTime completedAt;
    public LocalDateTime extendedDueAt;
    public String extensionReason;
    public String rejectReason;
    public Long handlerId;
    public LocalDateTime dueRemindedAt;
    public String completionNote;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
