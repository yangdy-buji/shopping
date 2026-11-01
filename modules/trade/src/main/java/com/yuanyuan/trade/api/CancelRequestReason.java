package com.yuanyuan.trade.api;

/** 付款后取消请求原因（OrderCancelRequested.reason）：冷静期内一键取消、冷静期后申请取消（变更 #24）、早期欺诈预警。 */
public enum CancelRequestReason {
    BUYER_CANCEL_IN_COOLING,
    BUYER_CANCEL_REQUEST,
    EARLY_FRAUD_WARNING,
    OPS_CANCEL
}
