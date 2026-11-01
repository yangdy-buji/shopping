package com.yuanyuan.product.infrastructure.offer;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 表 brand_authorization（JSON 列以字符串存取，由应用层用 Jackson 转换）。 */
@TableName("brand_authorization")
public class BrandAuthorizationRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public Long brandId;
    public String authType;
    public String evidence;
    public java.time.LocalDate validTo;
    public String status;
    public Long reviewerId;
    public String reviewNote;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
