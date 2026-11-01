package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("price_change_request")
public class PriceChangeRequestRow {
    @TableId(type = IdType.ASSIGN_ID)
    public Long id;

    public String requestId;
    public Long batchId;
    public Long sellerId;
    public Long offerId;
    public Long productId;
    public String priceType;
    public BigDecimal currentAmount;
    public BigDecimal newAmount;
    public String currency;
    public LocalDateTime startAt;
    public LocalDateTime endAt;
    public String source;
    /** GuardrailHit 名称的 JSON 数组 */
    public String guardrailHits;

    public String status;
    public Long priceId;
    public Long operatorId;
    public Long approverId;
    public String reason;
    public String reviewReason;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
