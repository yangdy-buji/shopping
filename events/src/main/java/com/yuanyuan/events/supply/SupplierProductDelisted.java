package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 货源商品（或其部分变体）被供应商下架。bizNo = 货源商品外部 id。消费方：商品（平台 SPI S10，开关 supply.offer-sync：没有其他可售来源的 offer
 * 下架，原因码 SUPPLIER_DELISTED；供应链在同一事务里已把对应虚拟仓清零或按同仓备用货源重算）、引流（G4 暂停排期帖）。
 *
 * @param extVariantIds 下架的变体；整个商品下架时为该商品的全部变体
 * @param offerIds 受影响的绑定 offer
 */
public record SupplierProductDelisted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long supplierId,
        long sourceProductId,
        String extProductId,
        List<String> extVariantIds,
        List<Long> offerIds,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SupplierProductDelisted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
