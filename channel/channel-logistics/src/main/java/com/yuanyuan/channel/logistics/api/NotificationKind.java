package com.yuanyuan.channel.logistics.api;

/** webhook 标准化后的通知种类；IGNORED 为不关心的事件类型（收件箱记 IGNORED，不发布事件）。 */
public enum NotificationKind {
    TRACKING,
    COST_ADJUSTMENT,
    VOID_RESULT,
    IGNORED
}
