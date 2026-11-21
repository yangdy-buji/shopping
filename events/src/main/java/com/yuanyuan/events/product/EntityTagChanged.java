package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 实例标签变更（专题“模型扩展与打标”§8）。bizNo = entityType:entityId。一期无订阅方（能力与搜索走 OfferChanged），供二期使用。
 *
 * @param entityType PRODUCT / OFFER
 * @param op TAG / UNTAG / EXPIRE
 */
public record EntityTagChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String entityType,
        String entityId,
        String code,
        String value,
        String op,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public EntityTagChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
