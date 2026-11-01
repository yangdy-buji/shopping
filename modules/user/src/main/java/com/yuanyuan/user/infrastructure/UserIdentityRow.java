package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("user_identity")
public class UserIdentityRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long userId;
    public String provider;
    public String providerSubject;
    public LocalDateTime createdAt;
}
