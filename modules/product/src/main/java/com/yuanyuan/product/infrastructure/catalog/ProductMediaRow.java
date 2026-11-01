package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 product_media（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("product_media")
public class ProductMediaRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long productId;
    public Long familyId;
    public String mediaType;
    public String url;
    public String altText;
    public Integer sort;
    public LocalDateTime createdAt;
}
