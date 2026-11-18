package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 采购单取消请求（{@code PurchaseOrderApi.requestCancel} 返回 PENDING 的那些）有了结果。消费方：履约（S6，按行写拦截结果并发 InterceptResult）。
 * bizNo = requestNo。
 */
public record PurchaseOrderCancelResolved(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String requestNo,
        String poNo,
        String deliveryNo,
        List<Line> lines,
        String bizCode)
        implements DomainEvent, BizCoded {

    public PurchaseOrderCancelResolved {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** @param itemId 订单行 */
    public record Line(long itemId, int quantity, boolean success) {}
}
