package com.yuanyuan.fulfillment.infrastructure;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.LocalDateTime;

/** fulfillment_order 行（public 字段，列名下划线自动映射）。 */
@TableName("fulfillment_order")
public class FulfillmentOrderRow {
    @TableId(type = IdType.INPUT)
    public Long id;

    public String fulfillmentNo;
    public String orderNo;
    public String parentOrderNo;
    /** 子单业务身份（平台 SPI A5）：建单时取 FulfillCommand.bizCode，之后不变；只存储与传递。 */
    public String bizCode;

    public Long sellerId;
    public Long buyerId;
    public FulfillmentType fulfillmentType;
    public Integer periodNo;
    public DeliveryBy deliveryBy;
    public String status;
    public LocalDateTime shippedEventAt;
    public LocalDateTime deliveredEventAt;
    public LocalDateTime fulfilledAt;
    /** 迭代 5 切片 5A：虚拟履约失败重试。 */
    public Integer retryCount;

    public LocalDateTime nextRetryAt;
    public String lastError;
    public Integer version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;
}
