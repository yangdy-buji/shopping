package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 attribute（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("attribute")
public class AttributeRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String code;
    public String name;
    public String type;
    public String inputType;
    public String unit;
    public Boolean deleted;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
