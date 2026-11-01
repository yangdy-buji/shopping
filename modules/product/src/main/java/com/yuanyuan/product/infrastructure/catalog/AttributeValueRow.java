package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 attribute_value（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("attribute_value")
public class AttributeValueRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long attributeId;

    @TableField("`value`")
    public String value;

    public Integer sort;
    public Boolean deleted;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
