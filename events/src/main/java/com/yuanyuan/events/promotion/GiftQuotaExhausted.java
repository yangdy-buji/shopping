package com.yuanyuan.events.promotion;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 赠品份数用尽：详情页标签改为“赠品已赠完”。bizNo = promotionId。
 */
public record GiftQuotaExhausted(
        String eventId, String bizNo, Instant occurredAt, long promotionId, List<Long> affectedOfferIds, String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public GiftQuotaExhausted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
