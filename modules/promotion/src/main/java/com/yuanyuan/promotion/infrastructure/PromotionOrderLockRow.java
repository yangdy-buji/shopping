package com.yuanyuan.promotion.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** promotion_order_lock 行（主键为父单号，不用雪花 id）。 */
public class PromotionOrderLockRow {
    public String parentOrderNo;
    public Long buyerId;
    /** LOCKED / USED / RELEASED */
    public String status;

    public BigDecimal discount;
    public String currency;
    public LocalDateTime tombstoneUntil;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
