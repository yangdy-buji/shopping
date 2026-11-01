package com.yuanyuan.events.product;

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
        boolean publishIntent)
        implements DomainEvent {

    public ListingSubmissionApproved {
        offerIds = offerIds == null ? List.of() : List.copyOf(offerIds);
    }
}
