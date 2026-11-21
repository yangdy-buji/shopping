package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.FulfillmentType;
import java.time.Instant;
import java.util.Set;

/**
 * offer 变更（product-events）。订阅方：库存（实物且已绑定产品的 CREATED、或 PRODUCT_BOUND 时在默认仓建 0 库存行）、
 * 搜索（更新 offers 摘要）、交易（购物车失效）、营销、listing。bizNo = offerId。
 *
 * @param productId 待审核 DRAFT 时为空
 * @param productType GOODS / SERVICE / VIRTUAL（待审核时取提交草稿）；用字符串避免事件库依赖商品模块的枚举
 * @param changedFields EDITED 时的字段路径，如 returnPolicy.returnDays
 */
public record OfferChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long offerId,
        Long productId,
        long sellerId,
        OfferChangeType changeType,
        String productType,
        FulfillmentType fulfillmentType,
        boolean giftOnly,
        Set<String> changedFields,
        int version,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public OfferChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
