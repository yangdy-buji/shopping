package com.yuanyuan.events.product;

/** offer 变更类型；PRODUCT_BOUND 为待审核产品审核通过后回填 productId。 */
public enum OfferChangeType {
    CREATED,
    EDITED,
    ON_SHELF,
    OFF_SHELF,
    BANNED,
    UNBANNED,
    SERVICES_CHANGED,
    PRODUCT_BOUND,
    /** 后台删除（逻辑删除，变更 iteration-5 #1054）；删除前必已下架。 */
    DELETED
}
