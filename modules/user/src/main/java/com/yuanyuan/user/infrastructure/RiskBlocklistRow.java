package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("risk_blocklist")
public class RiskBlocklistRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    @TableField("`type`")
    public String type;

    public String valueHash;
    public String valueDisplay;
    public String reason;
    public String source;
    public LocalDateTime expiresAt;
    public String status;
    public Long createdBy;
    public Long removedBy;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
