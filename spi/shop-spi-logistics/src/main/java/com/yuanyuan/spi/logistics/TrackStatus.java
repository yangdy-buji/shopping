package com.yuanyuan.spi.logistics;

/** 标准轨迹状态（7 个；包把原始状态码映射到这里，原始码与描述原样带回）。与平台 {@code StandardTrackStatus} 同值。 */
public enum TrackStatus {
    PRE_TRANSIT,
    PICKED_UP,
    IN_TRANSIT,
    OUT_FOR_DELIVERY,
    DELIVERED,
    EXCEPTION,
    RETURN_TO_SENDER
}
