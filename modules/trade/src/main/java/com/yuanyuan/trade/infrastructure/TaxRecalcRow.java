package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 降级估算税的补算记录（order_tax_recalc，一张子单一行）。 */
@TableName("order_tax_recalc")
public class TaxRecalcRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String orderNo;
    public String parentOrderNo;
    public String shipToState;
    public String currency;
    public BigDecimal estimatedTax;
    public BigDecimal estimatedFee;
    public BigDecimal engineTax;
    public BigDecimal engineFee;
    public BigDecimal diffAmount;
    public String calculationId;
    public String status;
    public Integer attempts;
    public String lastError;
    public LocalDateTime paidAt;
    public LocalDateTime quotedAt;
    public LocalDateTime committedAt;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
    public Integer version;
}
