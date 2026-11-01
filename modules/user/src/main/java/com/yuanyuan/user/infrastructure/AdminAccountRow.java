package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("admin_account")
public class AdminAccountRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String loginEmail;
    public String passwordHash;
    public String name;
    public byte[] mfaSecretEnc;
    public Boolean mustChangePassword;
    public String status;
    public LocalDateTime lastLoginAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
