package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("purchase_limit")
public class PurchaseLimitRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long sellerId;
    public String scopeType;
    public Long scopeId;
    public BigDecimal perOrderMax;
    public BigDecimal perBuyerMax;
    public String windowType;
    public String countDimensions;
    public Boolean refundReturns;
    public LocalDateTime startAt;
    public LocalDateTime endAt;
    public Boolean hot;
    public Integer priority;
    public String status;
    public Long operatorId;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
