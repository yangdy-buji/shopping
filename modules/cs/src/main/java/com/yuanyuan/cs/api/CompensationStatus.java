package com.yuanyuan.cs.api;

/** 赔付单状态：PENDING_APPROVAL → APPROVED / REJECTED / CANCELLED；APPROVED → PAID；PAID → PENDING_PAYOUT（未用券改打款）→ PAID。 */
public enum CompensationStatus {
    PENDING_APPROVAL,
    APPROVED,
    PAID,
    PENDING_PAYOUT,
    REJECTED,
    CANCELLED
}
