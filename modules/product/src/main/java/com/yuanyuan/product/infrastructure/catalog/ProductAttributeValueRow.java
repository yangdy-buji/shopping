package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** 表 product_attribute_value（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("product_attribute_value")
public class ProductAttributeValueRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long productId;
    public Long attributeId;
    public Long valueId;
    public String textValue;
    public java.math.BigDecimal numValue;
    public String source;
}
