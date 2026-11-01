package com.yuanyuan.events.product;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 产品提交审核结果（product-events）。订阅方：通知、listing（回填发品任务状态）。bizNo = submissionId。 */
public record ProductSubmissionReviewed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long submissionId,
        long sellerId,
        boolean approved,
        Long productId,
        Long listingTaskId)
        implements DomainEvent {}
