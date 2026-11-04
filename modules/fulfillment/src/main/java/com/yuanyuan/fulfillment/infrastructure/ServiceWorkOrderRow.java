package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** service_work_order 行（迭代 6 切片 6A；public 字段，列名下划线自动映射）。 */
@TableName("service_work_order")
public class ServiceWorkOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String workOrderNo;
    public String fulfillmentNo;
    public String orderNo;
    public Long itemId;
    public Long parentItemId;
    public Long sellerId;
    public Long buyerId;
    public Long serviceOfferId;
    public Long serviceProductId;
    public String serviceType;
    public String title;
    public BigDecimal quantity;
    public String requiredLicenses;
    public String combinedWith;
    public String deliveryNo;
    public byte[] addressSnapshot;
    public String serviceZip;
    public String serviceState;
    public Long providerId;
    public Long technicianId;
    public Long slotId;
    public String holdNo;
    public LocalDate scheduledDate;
    public String windowCode;
    public LocalDateTime windowStart;
    public LocalDateTime windowEnd;
    public String timeZone;
    public String status;
    public Integer rescheduleCount;
    public Integer noShowCount;
    public Integer reassignCount;
    public String failReason;
    public String cancelReason;
    public String holdBizNo;
    public String redoOf;
    public Integer seq;
    public LocalDateTime goodsDeliveredAt;
    public LocalDateTime scheduleDueAt;
    public LocalDateTime expireAt;
    public LocalDateTime visitRemindedAt;
    public LocalDateTime startedAt;
    public LocalDateTime completedAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
