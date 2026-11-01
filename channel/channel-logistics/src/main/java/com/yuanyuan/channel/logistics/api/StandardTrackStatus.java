package com.yuanyuan.channel.logistics.api;

/** 标准轨迹状态（Logistics SPI 7 个状态；适配器把原始状态码映射到这里，原始码与描述原样保存）。 */
public enum StandardTrackStatus {
    PRE_TRANSIT,
    PICKED_UP,
    IN_TRANSIT,
    OUT_FOR_DELIVERY,
    DELIVERED,
    EXCEPTION,
    RETURN_TO_SENDER
}
