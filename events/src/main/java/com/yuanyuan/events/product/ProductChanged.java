package com.yuanyuan.events.product;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 产品层变更（product-events）。订阅方：搜索（按产品重建文档）、web-buyer 缓存、交易（BLOCKED：关闭待支付订单，
 * 已付款未出库的发起系统售后）、listing。bizNo = productId。
 */
public record ProductChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long productId,
        long familyId,
        ProductChangeType changeType,
        int version)
        implements DomainEvent {}
