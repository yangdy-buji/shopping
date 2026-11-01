package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("price_guardrail")
public class PriceGuardrailRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String scope;
    public Long scopeId;
    public BigDecimal minPrice;
    public BigDecimal maxPrice;
    public BigDecimal maxDropPct;
    public BigDecimal maxRisePct;
    public BigDecimal minMarginPct;
    public Boolean requireApproval;
    public Long updatedBy;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
