package com.yuanyuan.product.api;

/** 改价单状态：护栏未触发即 APPLIED；触发后 NEED_CONFIRM（二次确认）或 PENDING_APPROVAL（主管审批）；拦截类命中为 REJECTED。 */
public enum ChangeRequestStatus {
    APPLIED,
    NEED_CONFIRM,
    PENDING_APPROVAL,
    REJECTED,
    CANCELED
}
