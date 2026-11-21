package com.yuanyuan.events.promotion;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 活动或券模板预算用到 80% 与 100%：运营告警。bizNo = refType:refId。
 *
 * @param refType PROMOTION / COUPON_TEMPLATE / PROMO_CODE
 */
public record BudgetAlert(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String refType,
        long refId,
        Money budget,
        Money used,
        int percent,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public BudgetAlert {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
