package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("admin_role")
public class AdminRoleRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String name;
    /** 权限点 code 的 JSON 数组 */
    public String permissions;

    public Boolean preset;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
