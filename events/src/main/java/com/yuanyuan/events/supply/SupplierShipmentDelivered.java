package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 供应商报告签收（承运商追踪通常先到，履约只在追踪长期无签收时兜底使用）。bizNo = poNo + ":" + trackingNo。 */
public record SupplierShipmentDelivered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String deliveryNo,
        String poNo,
        String orderNo,
        String trackingNo,
        Instant deliveredAt,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierShipmentDelivered {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
