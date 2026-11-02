package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** promo_code 行。 */
@TableName("promo_code")
public class PromoCodeRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long templateId;
    public Long sellerId;
    public String code;
    public String kind;
    public String batchNo;
    public Integer maxRedemptions;
    public Integer redeemedCount;
    public BigDecimal budget;
    public BigDecimal usedAmount;
    public Integer alerted;
    public String status;
    public Long createdBy;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
