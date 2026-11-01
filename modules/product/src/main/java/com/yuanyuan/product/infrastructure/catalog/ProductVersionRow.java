package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 product_version（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("product_version")
public class ProductVersionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long productId;
    public Integer version;
    public String content;
    public Long operatorId;
    public LocalDateTime createdAt;
}
