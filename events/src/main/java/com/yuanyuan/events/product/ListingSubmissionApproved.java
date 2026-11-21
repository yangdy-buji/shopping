package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 发品协议提交审核通过（product-events）。订阅方：listing（回填站内任务）、notification、工作台待办计数。bizNo = submissionNo。
 *
 * @param clientType API / MCP / AGENT_INTERNAL / WORKBENCH（字符串，事件库不依赖商品模块的枚举）
 */
public record ListingSubmissionApproved(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String submissionNo,
        long sellerId,
        String externalRef,
        int revision,
        String clientType,
        List<Long> offerIds,
        boolean publishIntent,
        String bizCode)
        implements DomainEvent, BizCoded {

    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ListingSubmissionApproved {
        bizCode = bizCode == null ? "" : bizCode;
        offerIds = offerIds == null ? List.of() : List.copyOf(offerIds);
    }
}
