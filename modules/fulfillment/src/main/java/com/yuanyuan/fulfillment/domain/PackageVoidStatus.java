package com.yuanyuan.fulfillment.domain;

/**
 * 包裹面单作废状态（package.void_status 存字符串）：比渠道的 VoidStatus 多一个 REQUESTED——
 * 调用方事务内登记作废、事务提交后再提交渠道，提交失败留在 REQUESTED 由 void-retry 任务重试（VoidService）。
 */
public enum PackageVoidStatus {
    NONE,
    REQUESTED,
    SUBMITTED,
    REFUNDED,
    REJECTED
}
