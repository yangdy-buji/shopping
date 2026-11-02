package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/** coupon 行。 */
@TableName("coupon")
public class CouponRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public Long templateId;
    public Long sellerId;
    public Long buyerId;
    public String source;
    public Long codeId;
    public String issueBatchNo;
    public String requestId;
    public BigDecimal faceValue;
    public String status;
    public LocalDateTime validFrom;
    public LocalDateTime validTo;
    public String lockedOrderNo;
    public LocalDateTime lockedAt;
    public String usedOrderNo;
    public LocalDateTime usedAt;
    public BigDecimal discountAmount;
    public String currency;
    public String voidReason;
    public LocalDateTime expiringNotifiedAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
