package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 category_attribute（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("category_attribute")
public class CategoryAttributeRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long categoryId;
    public Long attributeId;
    public Boolean required;
    public Boolean searchable;
    public Integer sort;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
