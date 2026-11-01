package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("auth_session")
public class AuthSessionRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String accountType;
    public Long accountId;
    public String sessionIdHash;
    public String revokeTokenHash;
    public String deviceId;
    public String deviceLabel;
    public String ipRegion;
    public LocalDateTime lastSeenAt;
    public LocalDateTime expiresAt;
    public LocalDateTime revokedAt;
    public LocalDateTime createdAt;
}
