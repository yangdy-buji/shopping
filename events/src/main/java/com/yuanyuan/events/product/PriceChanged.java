package com.yuanyuan.events.product;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 改价生效、限时价到点开始或结束（product-events，由商品模块的价格子域发布）。订阅方：搜索（起价）、web-buyer 缓存、
 * 交易（到手价缓存失效）、营销；商品模块自身据此判定 publish_intent 自动上架。bizNo = offerId。
 *
 * @param priceType LIST / SALE / MSRP 等（价格模型 price_type），用字符串避免事件库依赖商品模块的枚举
 * @param oldAmount 首次设价时为空
 */
public record PriceChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long offerId,
        long productId,
        long sellerId,
        String priceType,
        Money oldAmount,
        Money newAmount,
        long priceVersion,
        Instant effectiveAt)
        implements DomainEvent {}
