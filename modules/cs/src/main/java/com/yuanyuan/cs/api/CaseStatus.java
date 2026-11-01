package com.yuanyuan.cs.api;

/** 工单状态（迁移表在 cs.domain）；WAIT_REQUESTER 期间暂停 SLA 计时。 */
public enum CaseStatus {
    NEW,
    ASSIGNED,
    WAIT_REQUESTER,
    WAIT_SELLER,
    WAIT_INTERNAL,
    RESOLVED,
    CLOSED,
    REOPENED
}
