package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 采购单预计发货晚于对买家的承诺（supply.sla-check）。消费方：履约（S6，登记新预计发货日后走现有延迟通知）。bizNo = poNo。
 *
 * @param newShipBy 新的预计发货时间；供应商给不出时为空（履约按默认顺延）
 * @param reasonCode SUPPLIER_DELAY / SUPPLIER_OUT_OF_STOCK
 */
public record PurchaseOrderDelayed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String poNo,
        String deliveryNo,
        String orderNo,
        Instant newShipBy,
        String reasonCode,
        String bizCode)
        implements DomainEvent, BizCoded {

    public PurchaseOrderDelayed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
