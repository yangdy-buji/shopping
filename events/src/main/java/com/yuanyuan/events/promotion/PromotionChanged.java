package com.yuanyuan.events.promotion;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 活动上线、暂停、结束或范围变化：搜索与详情页刷新活动标签、交易到手价缓存失效。范围大时 affected 列表为空，消费方按 scope 字段处理。
 * 设计带 ScopeRule，事件库不能依赖模块类型，展开为基本字段（变更 #27）。bizNo = promotionId。
 *
 * @param type PromotionType 名称
 * @param status PromotionStatus 名称
 */
public record PromotionChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long promotionId,
        String type,
        String status,
        List<Long> affectedProductIds,
        List<Long> affectedOfferIds,
        boolean scopeAll,
        List<Long> scopeCategoryIds,
        List<Long> scopeBrandIds,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public PromotionChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
