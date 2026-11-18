package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 货源库存变化（Webhook 或定时拉取）。供应链已在同一事务里经 {@code StockManageApi.syncSupplierAvailable} 写入绑定 offer 的虚拟仓可售数，
 * 库存模块不据此改数（总控决定 S1-1）；本事件给其他订阅方（一期无消费方）。bizNo = 货源变体外部 id。
 *
 * @param sourceVariantId supply_source_variant.id
 * @param available 供应商报告的可用数（各仓合计）
 * @param offerIds 绑定的平台 offer
 */
public record SupplierStockChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long supplierId,
        long sourceVariantId,
        String extVariantId,
        long available,
        Instant observedAt,
        List<Long> offerIds,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierStockChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
