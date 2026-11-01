package com.yuanyuan.product.infrastructure.offer;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 warranty_terms（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("warranty_terms")
public class WarrantyTermsRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String name;
    public Integer durationDays;
    public String coverage;
    public Integer version;
    public String status;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
