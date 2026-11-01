package com.yuanyuan.settlement.api;

/** 自营收入确认时点（用户决定 #2：默认发货时 SHIPPED，sys_config 开关可切换为签收时 DELIVERED）。 */
public enum RecognitionPoint {
    SHIPPED,
    DELIVERED
}
