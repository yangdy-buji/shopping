package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** order_tag 表行。 */
@TableName("order_tag")
public class OrderTagRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String entityType;
    public String entityNo;
    public String tagCode;
    public String value;
    public String source;
    public String sourceRef;
    public String status;
    public Long revokedBy;
    public LocalDateTime revokedAt;
    public Long createdBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
