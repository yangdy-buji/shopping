package com.yuanyuan.notification.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("notification_order_digest")
public class OrderDigestRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String parentOrderNo;
    public String orderNo;
    public String kind;
    public Long userId;
    public Integer expectedCount;
    public String payload;
    public LocalDateTime createdAt;
}
