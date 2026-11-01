package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("operation_log")
public class OperationLogRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String accountType;
    public Long accountId;
    public Long sellerId;
    public String action;
    public String targetType;
    public String targetId;
    /** JSON */
    public String detail;

    public String reason;
    public String ip;
    public String userAgent;
    public String requestId;
    public LocalDateTime createdAt;
}
