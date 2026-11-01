package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("open_api_key")
public class OpenApiKeyRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long sellerId;
    public String name;
    public String keyPrefix;
    public String keyHash;
    /** JSON 数组。 */
    public String scopes;

    public String status;
    public LocalDateTime expiresAt;
    public LocalDateTime lastUsedAt;
    public Long createdBy;
    public Long revokedBy;
    public Long rotatedFrom;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
