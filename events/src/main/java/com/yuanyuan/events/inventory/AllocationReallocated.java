package com.yuanyuan.events.inventory;

import com.yuanyuan.common.DomainEvent;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * 运营改派发货仓（inventory-events，迭代 2 切片 1）。订阅：履约（未出库的更新发货单；原仓已出库时在新仓新建发货单）。bizNo = orderNo。
 */
public record AllocationReallocated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long itemId,
        long fromWarehouseId,
        long toWarehouseId,
        BigDecimal quantity)
        implements DomainEvent {}
