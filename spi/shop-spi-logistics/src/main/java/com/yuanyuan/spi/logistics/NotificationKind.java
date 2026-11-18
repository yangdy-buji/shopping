package com.yuanyuan.spi.logistics;

/** webhook 标准化后的通知种类；IGNORED 为平台不关心的事件类型。与平台 {@code NotificationKind} 同值。 */
public enum NotificationKind {
    TRACKING,
    COST_ADJUSTMENT,
    VOID_RESULT,
    IGNORED
}
