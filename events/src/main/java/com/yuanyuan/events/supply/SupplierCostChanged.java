package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 货源成本变化。涨幅超过 sys_config {@code supply.cost.pause-threshold}（缺省 0.05）时 {@code paused = true}。bizNo = 货源变体外部 id。
 * 消费方：商品（平台 SPI S10，开关 supply.offer-sync：paused 时没有其他可售来源的 offer 下架、开 COST_PAUSED 运营工单；供应链在同一事务里已暂停该货源、
 * 虚拟仓清零）、引流（G4 暂停排期帖）。
 *
 * @param oldCost 变化前成本，首次登记为空
 * @param changeRatio (新 - 旧) / 旧，首次为空
 */
public record SupplierCostChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long supplierId,
        long sourceVariantId,
        String extVariantId,
        Money oldCost,
        Money newCost,
        BigDecimal changeRatio,
        boolean paused,
        List<Long> offerIds,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierCostChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
