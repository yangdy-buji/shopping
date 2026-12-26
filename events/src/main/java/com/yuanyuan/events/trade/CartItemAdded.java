package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.time.Instant;

/**
 * 登录购物车加购（trade-events）：同用户同 offer 5 分钟内只发一次，改数量不发；游客购物车不发。订阅：report（加购漏斗）、notification（弃购邮件，后续迭代）。
 * bizNo = userId。
 * @param testProduct 加购的是测试商品（变更 iteration-5 #1056）：不进漏斗。旧事件没有该字段，按 false
 */
public record CartItemAdded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        String lineKey,
        long offerId,
        long productId,
        Quantity quantity,
        Money currentPrice,
        String bizCode,
        Boolean testProduct)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public CartItemAdded {
        bizCode = bizCode == null ? "" : bizCode;
        testProduct = Boolean.TRUE.equals(testProduct);
    }

    /** 追加 testProduct 之前的签名（变更 iteration-5 #1056）。 */
    public CartItemAdded(
            String eventId,
            String bizNo,
            Instant occurredAt,
            long userId,
            String lineKey,
            long offerId,
            long productId,
            Quantity quantity,
            Money currentPrice,
            String bizCode) {
        this(eventId, bizNo, occurredAt, userId, lineKey, offerId, productId, quantity, currentPrice, bizCode, false);
    }
}
