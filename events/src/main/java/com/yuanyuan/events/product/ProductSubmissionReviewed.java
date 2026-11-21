package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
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
        Long listingTaskId,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ProductSubmissionReviewed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
