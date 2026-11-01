package com.yuanyuan.events.inventory;

import com.yuanyuan.common.DomainEvent;
import java.math.BigDecimal;
import java.time.Instant;

/** 可售量低于阈值。订阅：工作台待办计数、report。bizNo = offerId。 */
public record StockLow(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long offerId,
        long warehouseId,
        BigDecimal available,
        BigDecimal threshold)
        implements DomainEvent {}
