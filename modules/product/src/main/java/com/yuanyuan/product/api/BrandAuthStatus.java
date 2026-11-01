package com.yuanyuan.product.api;

/** 品牌授权状态；ACTIVE 且 valid_to 已过按 EXPIRED 读时判定。 */
public enum BrandAuthStatus {
    PENDING,
    ACTIVE,
    EXPIRED,
    REVOKED
}
