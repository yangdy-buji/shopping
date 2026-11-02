package com.yuanyuan.fulfillment.api;

/** 打单失败原因（进入人工打单队列并展示给仓库）；AFTERSALE_HOLD / RISK_HOLD / DISPUTE_HOLD 为不满足自动条件的暂停原因。 */
public enum LabelFailReason {
    ADDRESS_INVALID,
    MISSING_WEIGHT,
    NO_PACKAGING,
    NO_RATE,
    INSUFFICIENT_BALANCE,
    CARRIER_REJECTED,
    PROVIDER_ERROR,
    RESTRICTED,
    AFTERSALE_HOLD,
    RISK_HOLD,
    /** 拒付暂停（迭代 4）。 */
    DISPUTE_HOLD
}
