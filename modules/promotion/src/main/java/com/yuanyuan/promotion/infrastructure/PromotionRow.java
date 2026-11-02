package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** promotion 行。 */
@TableName("promotion")
public class PromotionRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;

    @TableField("`type`")
    public String type;

    public String name;
    public String scope;
    public String rules;
    public Boolean includeSalePrice;

    @TableField("`exclusive`")
    public Boolean exclusive;

    public LocalDateTime startAt;
    public LocalDateTime endAt;
    public BigDecimal budget;
    public BigDecimal usedAmount;
    public Integer giftQuota;
    public Integer giftUsed;
    public String currency;
    public String bearer;
    public Integer priority;
    public String termsVersion;
    public String status;
    public Integer budgetAlerted;
    public Long createdBy;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
