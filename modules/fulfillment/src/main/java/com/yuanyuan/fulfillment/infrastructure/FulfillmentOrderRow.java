package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** fulfillment_order 行（public 字段，列名下划线自动映射）。 */
@TableName("fulfillment_order")
public class FulfillmentOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String fulfillmentNo;
    public String orderNo;
    public String parentOrderNo;
    public Long sellerId;
    public Long buyerId;
    public String fulfillmentType;
    public Integer periodNo;
    public String deliveryBy;
    public String status;
    public LocalDateTime shippedEventAt;
    public LocalDateTime deliveredEventAt;
    public LocalDateTime fulfilledAt;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
