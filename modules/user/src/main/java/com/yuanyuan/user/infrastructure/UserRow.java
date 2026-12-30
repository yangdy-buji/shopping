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
    /** E.164；中国站手机号验证码注册的账号有手机号、没有邮箱（cn-#27）。 */
    public String phone;

    public String nickname;
    /** 头像公开地址（cn-#160），没有为 null。 */
    public String avatarUrl;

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
