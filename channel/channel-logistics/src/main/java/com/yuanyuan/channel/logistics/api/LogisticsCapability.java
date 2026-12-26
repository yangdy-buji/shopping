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
    HANDOVER,
    /** 预计送达（预计送达端口，契约 1.4，cn-#126）。 */
    DELIVERY_TIME,
    /** 按运单号查实际运费（实际运费端口，契约 1.4，cn-#126）。 */
    SHIPPING_COST
}
