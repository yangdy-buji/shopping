package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("`user`")
public class UserRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String email;
    public Boolean emailVerified;
    public String nickname;
    public String accountStatus;
    public String status;
    public String registerSource;
    public String termsVersion;
    public String privacyVersion;
    public LocalDateTime termsAcceptedAt;
    public LocalDateTime lastLoginAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
