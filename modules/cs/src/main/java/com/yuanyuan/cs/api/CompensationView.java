package com.yuanyuan.cs.api;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 赔付单视图。
 *
 * @param payoutRef 人工打款登记的凭证号（PAID 后有值；只给后台，买家端不带出，变更 5-#795）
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
        Instant createdAt,
        String payoutRef) {}
