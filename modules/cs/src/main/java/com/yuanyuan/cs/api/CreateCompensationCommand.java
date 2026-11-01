package com.yuanyuan.cs.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;

/**
 * 建赔付单（坐席安抚、投诉判定附带）；幂等键 sourceType + sourceNo（GOODWILL 时 sourceNo = requestId）。审批级别按 compensation_approval_rule 计算，审批人须与发起人不同。
 */
public record CreateCompensationCommand(
        String requestId,
        CompensationSource sourceType,
        String sourceNo,
        String caseNo,
        String orderNo,
        long userId,
        long sellerId,
        CompensationBearer bearer,
        CompensationType type,
        Money baseAmount,
        BigDecimal multiple,
        Money amount,
        PayoutMethod payoutMethod,
        String reason,
        long operatorId) {}
