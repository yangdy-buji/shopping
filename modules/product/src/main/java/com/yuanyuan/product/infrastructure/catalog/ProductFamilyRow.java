package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 product_family（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("product_family")
public class ProductFamilyRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long categoryId;
    public Long brandId;
    public String name;
    public String modelSeries;
    public String slug;
    public String variantAttrIds;
    public String commonAttrs;
    public String status;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
