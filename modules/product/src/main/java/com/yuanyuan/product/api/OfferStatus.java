package com.yuanyuan.product.api;

/** offer 状态：DRAFT → ON_SHELF ⇄ OFF_SHELF；BANNED 为运营强制下架并锁定。 */
public enum OfferStatus {
    DRAFT,
    ON_SHELF,
    OFF_SHELF,
    BANNED
}
