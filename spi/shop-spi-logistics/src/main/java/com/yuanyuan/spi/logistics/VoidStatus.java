package com.yuanyuan.spi.logistics;

/** 作废（退费）结果；与平台 {@code VoidStatus} 同值。 */
public enum VoidStatus {
    NONE,
    SUBMITTED,
    REFUNDED,
    REJECTED
}
