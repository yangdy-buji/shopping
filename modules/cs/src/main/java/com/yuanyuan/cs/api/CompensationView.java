package com.yuanyuan.cs.api;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 赔付单视图。
 */
public record CompensationView(
        String compensationNo,
        CompensationSource sourceType,
        String sourceNo,
        CompensationType type,
        CompensationBearer bearer,
        String caseNo,
        String aftersaleNo,
        String orderNo,
        long userId,
        Money amount,
        PayoutMethod payoutMethod,
        CompensationStatus status,
        int approvalLevel,
        Long createdBy,
        Long approvedBy,
        Long secondApprovedBy,
        Long couponId,
        Instant paidAt,
        Instant createdAt) {}
