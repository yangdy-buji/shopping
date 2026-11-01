package com.yuanyuan.config.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** sys_config 表行（平台配置模块归属）。 */
@TableName("sys_config")
public class SysConfigRow {
    @TableId(type = IdType.INPUT)
    public String configKey;

    public String configValue;
    public String valueType;
    public String description;
    public Integer version;
    public Long updatedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
