package com.yuanyuan.events.inventory;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 只在“有货 ⇄ 无货”切换时发出（按 offer 汇总各仓）。订阅：搜索、详情页缓存、商品（publish_intent 自动上架）、用户到货通知。bizNo = offerId。 */
public record StockChanged(
        String eventId, String bizNo, Instant occurredAt, long offerId, long productId, long sellerId, boolean inStock)
        implements DomainEvent {}
