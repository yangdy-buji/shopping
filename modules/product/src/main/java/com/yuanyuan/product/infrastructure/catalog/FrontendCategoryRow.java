package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 frontend_category（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("frontend_category")
public class FrontendCategoryRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long parentId;
    public String name;
    public String icon;
    public Integer sort;
    public String status;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
