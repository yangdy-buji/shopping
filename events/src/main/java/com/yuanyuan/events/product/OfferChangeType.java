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
    PRODUCT_BOUND
}
