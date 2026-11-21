package com.yuanyuan.events.product;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 发品审核超时（listing-events；切片 U4，变更 iteration-5 #274）：任务 product.listing-review-deadline 把一批新超时的提交合并为一个事件，
 * 每个提交只出现一次。订阅：通知（运营邮件 LISTING_REVIEW_OVERDUE）。bizNo = 第一个提交单号。不含个人信息。
 *
 * @param count 本批超时的提交数
 * @param submissionNos 单号（最多列 20 个，其余看后台超时队列）
 * @param oldestDeadlineAt 最早的审核截止时间
 */
public record ListingReviewOverdue(
        String eventId,
        String bizNo,
        Instant occurredAt,
        int count,
        List<String> submissionNos,
        Instant oldestDeadlineAt,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ListingReviewOverdue {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
