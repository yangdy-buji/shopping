package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 服务工单已创建（bizNo = 工单号；迭代 6 切片 6A）。交易据此置 SERVICE_PENDING（biz_no = 工单号）。redoOf 非空为返工单。 */
public record WorkOrderCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long itemId,
        long parentItemId,
        String serviceType,
        String status,
        String redoOf)
        implements DomainEvent {}
