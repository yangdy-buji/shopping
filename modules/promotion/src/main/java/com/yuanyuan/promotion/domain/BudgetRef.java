package com.yuanyuan.promotion.domain;

/**
 * 预算的归属（设计“并发控制”：used_amount 一律条件更新）。枚举名即 BudgetAlert 事件的 refType，不可改名。
 */
public enum BudgetRef {
    /** 活动（满减、满额包邮）：用尽时自动暂停并发 PromotionChanged。 */
    PROMOTION,
    /** 券模板：用尽时自动暂停。 */
    COUPON_TEMPLATE,
    /** 通用优惠码：只告警，由运营一键停用。 */
    PROMO_CODE
}
