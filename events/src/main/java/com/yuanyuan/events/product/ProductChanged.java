package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 产品层变更（product-events）。订阅方：搜索（按产品重建文档）、web-buyer 缓存、交易（BLOCKED：关闭待支付订单，
 * 已付款未出库的发起系统售后）、listing。bizNo = productId。
 *
 * @param blockSource BLOCKED 的来源：{@link #SOURCE_RECALL} = 召回单封禁（同一事务另发 ProductRecallOpened，交易按召回处理，不再按单纯封禁处理）；
 *     其余为空（变更 iteration-5 #181）
 */
public record ProductChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long productId,
        long familyId,
        ProductChangeType changeType,
        int version,
        String blockSource,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ProductChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }

    public static final String SOURCE_RECALL = "RECALL";
}
