package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 发货单的采购最终失败（没有可换的货源，或不可换源的拒单）。消费方：履约（S6：缺货登记新预计发货日走延迟通知，其他原因置待办）。bizNo = poNo。
 *
 * @param reasonCode {@code RejectReasonCode} 名称（OUT_OF_STOCK / ADDRESS_UNREACHABLE / PRICE_CHANGED / PRODUCT_DELISTED / OTHER），
 *     或 NO_SOURCE（没有可用绑定）、ACCOUNT_SUSPENDED
 */
public record PurchaseOrderFailed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String poNo,
        String deliveryNo,
        String orderNo,
        String reasonCode,
        String bizCode)
        implements DomainEvent, BizCoded {

    public PurchaseOrderFailed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
