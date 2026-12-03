package com.yuanyuan.user.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 行政区划（geo_region，中国站设计 §5.5，变更 cn-#6）。 */
@TableName("geo_region")
public class GeoRegionRow {
    @TableId(type = IdType.INPUT)
    public String code;

    public String name;
    public Integer level;
    public String parentCode;
    public Integer sortOrder;
    public Boolean enabled;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
