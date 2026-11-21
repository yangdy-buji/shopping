package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * 评价已发布（review-events，设计“评价”领域事件；迭代 5 切片 5B）。订阅方：搜索（按款重建评分与评价数）。
 * 主评与追评都会发；rating 为追评时为空。newAverage / newCount 为发布后的款级汇总（无评价时 newAverage 为空）。bizNo = reviewId。
 */
public record ReviewPublished(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long reviewId,
        long productId,
        long familyId,
        long sellerId,
        Integer rating,
        BigDecimal newAverage,
        int newCount,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ReviewPublished {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
