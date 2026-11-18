package com.yuanyuan.spi.supply;

/** 履约模式。 */
public enum FulfillmentMode {
    /** 供应商直接发给买家。 */
    DROPSHIP_TO_CONSUMER,
    /** 发到平台仓或集运仓（补货）。 */
    SHIP_TO_WAREHOUSE
}
