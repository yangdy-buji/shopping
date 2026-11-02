package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** shipping_rule 行（public 字段，列名下划线自动映射）。 */
@TableName("shipping_rule")
public class ShippingRuleRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public Integer priority;
    public String direction;
    public BigDecimal weightMinOz;
    public BigDecimal weightMaxOz;
    public String addressTypes;
    public String hazmatClasses;
    public BigDecimal maxLengthIn;
    public BigDecimal maxGirthIn;
    public String candidateServices;
    public String strategy;
    public Integer maxTransitDays;
    public Boolean enabled;
    public Integer version;
    public LocalDateTime updatedAt;
}
