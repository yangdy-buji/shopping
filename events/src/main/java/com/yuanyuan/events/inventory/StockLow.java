package com.yuanyuan.events.inventory;

import com.yuanyuan.common.BizCoded;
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
        BigDecimal threshold,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public StockLow {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
