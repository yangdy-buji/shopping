package com.yuanyuan.product.domain.price;

/** MSRP 核验状态：只有 VERIFIED 且在核验有效期内的 MSRP 可作划线价。 */
public enum MsrpVerifyStatus {
    PENDING,
    VERIFIED,
    REJECTED
}
