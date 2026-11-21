package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 登录购物车删行（trade-events）。订阅：report、notification（取消弃购提醒）。bizNo = userId。
 *
 * @param reason BUYER / ORDERED / CLEARED
 */
public record CartItemRemoved(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        String lineKey,
        long offerId,
        String reason,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public CartItemRemoved {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
