package com.yuanyuan.events.product;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 发品协议提交被审核驳回（product-events；同步校验失败不发事件，直接返回调用方）。订阅方同 {@link ListingSubmissionApproved}，
 * 二期 web-open 据此推送 webhook。bizNo = submissionNo。
 */
public record ListingSubmissionRejected(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String submissionNo,
        long sellerId,
        String externalRef,
        int revision,
        String clientType,
        int errorCount)
        implements DomainEvent {}
