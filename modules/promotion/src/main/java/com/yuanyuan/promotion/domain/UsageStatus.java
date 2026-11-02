package com.yuanyuan.promotion.domain;

/**
 * 营销占用（promotion_usage.status，库里存枚举名）的状态机：LOCKED（提交订单）→ USED（OrderPaid）/ RELEASED（未付关单）；
 * USED → RETURNED（整单全额退款且模板允许返还券）。迁移一律条件更新（WHERE status = 原状态）。
 */
public enum UsageStatus {
    LOCKED,
    USED,
    RELEASED,
    RETURNED
}
