package com.yuanyuan.spi.supply;

/** 物流追踪的标准状态。 */
public enum TrackingStatus {
    PRE_TRANSIT,
    IN_TRANSIT,
    OUT_FOR_DELIVERY,
    DELIVERED,
    EXCEPTION,
    RETURNED,
    UNKNOWN
}
