package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** service_area 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("service_area")
public class ServiceAreaRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long providerId;
    public String zipPrefix;
    public String serviceType;
    public String timeZone;
    public Integer leadDays;
    public String status;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
