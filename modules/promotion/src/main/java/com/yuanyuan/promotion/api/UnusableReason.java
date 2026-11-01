package com.yuanyuan.promotion.api;

/** 券不可用原因。 */
public enum UnusableReason {
    THRESHOLD_NOT_MET,
    OUT_OF_SCOPE,
    NOT_STACKABLE_WITH_PROMOTION,
    NOT_STARTED,
    EXPIRED,
    LOCKED_BY_OTHER_ORDER
}
