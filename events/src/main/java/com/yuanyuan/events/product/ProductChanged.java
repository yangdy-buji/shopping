package com.yuanyuan.events.product;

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
        String blockSource)
        implements DomainEvent {

    public static final String SOURCE_RECALL = "RECALL";

    /** 没有封禁来源的负载，前向兼容保留。 */
    public ProductChanged(
            String eventId,
            String bizNo,
            Instant occurredAt,
            long productId,
            long familyId,
            ProductChangeType changeType,
            int version) {
        this(eventId, bizNo, occurredAt, productId, familyId, changeType, version, null);
    }
}
