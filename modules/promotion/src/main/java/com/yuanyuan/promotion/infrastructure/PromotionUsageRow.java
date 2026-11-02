package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** promotion_usage 行。 */
@TableName("promotion_usage")
public class PromotionUsageRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String parentOrderNo;
    public Long buyerId;
    public Long sellerId;
    public String promoKind;
    public String refType;
    public Long refId;
    public Long templateId;
    public Long codeId;
    public BigDecimal amount;
    public Integer giftSets;
    public String giftLines;
    public BigDecimal refundedAmount;
    public String currency;
    public String bearer;
    public String purpose;
    public String allocations;
    public String status;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
