package com.yuanyuan.events.inventory;

import com.yuanyuan.common.BizCoded;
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
        BigDecimal quantity,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份为该子单身份（改派调用方在 ReallocateCommand 带入；平台 SPI A9，platform-spi #71）；紧凑构造器把 null（A9 之前登记的旧事件、调用方未带）归一为空串。 */
    public AllocationReallocated {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
