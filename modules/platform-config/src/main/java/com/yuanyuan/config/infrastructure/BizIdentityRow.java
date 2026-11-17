package com.yuanyuan.config.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** biz_identity 表行。 */
@TableName("biz_identity")
public class BizIdentityRow {
    @TableId(type = IdType.INPUT)
    public String code;

    public String name;
    public String parentCode;
    public String status;
    public Integer version;
    public Long createdBy;
    public LocalDateTime createdAt;
    public Long updatedBy;
    public LocalDateTime updatedAt;
}
