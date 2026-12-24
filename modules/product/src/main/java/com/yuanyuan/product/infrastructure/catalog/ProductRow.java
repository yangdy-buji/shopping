package com.yuanyuan.product.infrastructure.catalog;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 product（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("product")
public class ProductRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long familyId;
    public Long categoryId;
    public String productType;
    public String gtin;
    public Long brandId;
    public String modelNumber;
    public String title;
    public String variantAttrs;
    public String variantKey;
    public String mainImage;
    public String taxCode;
    public java.math.BigDecimal weightLb;
    public String packageDims;
    public String serviceSpec;
    public String compliance;
    public String tags;
    public String extAttrs;
    public String slug;
    public String bulletPoints;
    public String inTheBox;
    public java.math.BigDecimal netContent;
    public String netContentUnit;
    public Integer unitCount;
    public Boolean isBundle;
    public String bundleContents;
    public String shipRestriction;
    public String status;
    public String statusReason;
    public String dataSource;
    /** 逻辑删除：0 未删除，删除后等于 id（变更 iteration-5 #1054）；新建时不写，库里缺省 0。 */
    public Long deletedId;

    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;

    public boolean deleted() {
        return deletedId != null && deletedId != 0;
    }
}
