package com.yuanyuan.product.api;

/** 销售模式；一期只有 IN_STOCK，其余二期。 */
public enum SaleMode {
    IN_STOCK,
    SUBSCRIPTION,
    PRE_ORDER,
    DEPOSIT_PRESALE
}
