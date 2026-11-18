package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 货源商品（或其部分变体）被供应商下架；商品模块据此下架对应 offer（一期无消费方）。bizNo = 货源商品外部 id。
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
