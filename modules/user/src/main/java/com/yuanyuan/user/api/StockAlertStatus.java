package com.yuanyuan.user.api;

/** 到货通知状态（用户、商家与权限）。过期读时判定：WAITING 且 expires_at 已过按 EXPIRED 对待。 */
public enum StockAlertStatus {
    WAITING,
    NOTIFIED,
    CANCELLED,
    EXPIRED
}
