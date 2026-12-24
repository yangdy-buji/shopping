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
    /** 逻辑删除：0 未删除，删除后等于 id（变更 iteration-5 #1054）；新建时不写，库里缺省 0。 */
    public Long deletedId;

    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;

    public boolean deleted() {
        return deletedId != null && deletedId != 0;
    }
}
