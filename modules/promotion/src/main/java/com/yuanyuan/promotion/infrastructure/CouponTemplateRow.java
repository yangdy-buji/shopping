package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** coupon_template 行。 */
@TableName("coupon_template")
public class CouponTemplateRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String name;

    @TableField("`type`")
    public String type;

    public BigDecimal faceValue;
    public BigDecimal percentOff;
    public BigDecimal maxDiscount;
    public BigDecimal threshold;
    public String currency;
    public String scope;
    public String validityType;
    public LocalDateTime validFrom;
    public LocalDateTime validTo;
    public Integer validDays;
    public Integer totalQuantity;
    public Integer issuedCount;
    public Integer perUserLimit;
    public String distribution;
    public String purpose;
    public String audience;
    public Boolean stackWithThreshold;
    public Boolean returnOnRefund;
    public BigDecimal budget;
    public BigDecimal usedAmount;
    public String bearer;
    public Boolean crossSeller;
    public String termsVersion;
    public String status;
    public Integer budgetAlerted;
    public Long createdBy;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
