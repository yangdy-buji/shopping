package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 采购单实际成本（受理时）。消费方：结算（S7，直发订单按采购单实际成本个别计价结转）。bizNo = poNo。
 *
 * @param lines 订单行、offer、平台件数与平台每件实际成本（货源单价 × pack_qty）
 */
public record SupplierCostIncurred(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String poNo,
        String deliveryNo,
        String orderNo,
        long sellerId,
        long supplierId,
        Money actualTotal,
        List<Line> lines,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierCostIncurred {
        bizCode = bizCode == null ? "" : bizCode;
    }

    public record Line(long itemId, long offerId, int quantity, Money unitCost) {}
}
