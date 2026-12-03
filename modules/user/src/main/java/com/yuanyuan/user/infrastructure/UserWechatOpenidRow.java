package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 微信各端 openid（中国站 cn-#28）。 */
@TableName("user_wechat_openid")
public class UserWechatOpenidRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public Long userId;
    public String app;
    public String appId;
    public String openid;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
