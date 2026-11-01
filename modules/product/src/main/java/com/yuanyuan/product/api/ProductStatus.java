package com.yuanyuan.product.api;

/** 产品状态：DRAFT → ACTIVE → RETIRED；BLOCKED 为召回或违规。 */
public enum ProductStatus {
    DRAFT,
    ACTIVE,
    RETIRED,
    BLOCKED
}
