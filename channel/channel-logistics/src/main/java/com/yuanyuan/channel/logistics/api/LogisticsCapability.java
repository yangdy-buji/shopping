package com.yuanyuan.channel.logistics.api;

/** 供应商能力；“取号 / 面单”和“轨迹跟踪”可分开路由。 */
public enum LogisticsCapability {
    LABEL,
    RETURN_LABEL,
    VOID,
    TRACKING,
    TRACKING_PUSH,
    RATE,
    ADDRESS,
    HANDOVER
}
