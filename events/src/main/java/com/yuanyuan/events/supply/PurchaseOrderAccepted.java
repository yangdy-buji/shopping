package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/** 采购单被供应商受理（已付款或无需平台付款）。消费方：履约（S6）。bizNo = poNo。 */
public record PurchaseOrderAccepted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String poNo,
        String deliveryNo,
        String orderNo,
        long supplierId,
        String providerCode,
        List<String> extOrderIds,
        Money actualTotal,
        String bizCode)
        implements DomainEvent, BizCoded {

    public PurchaseOrderAccepted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
