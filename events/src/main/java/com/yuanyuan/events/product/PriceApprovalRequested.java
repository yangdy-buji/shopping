package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 改价触发护栏且需主管审批（product-events，由商品模块的价格子域发布；系统交互 §5 事件目录）。订阅方：通知（运营站内信与待办
 * PRICE_APPROVAL）。bizNo = changeRequestId。
 *
 * @param hits 护栏命中项（GuardrailHit 名称，如 DROP_OVER_LIMIT），用字符串避免事件库依赖商品模块的枚举
 */
public record PriceApprovalRequested(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long changeRequestId,
        long sellerId,
        long offerId,
        List<String> hits,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public PriceApprovalRequested {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
