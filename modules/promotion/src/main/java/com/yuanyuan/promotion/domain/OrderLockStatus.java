package com.yuanyuan.promotion.domain;

/**
 * 父单级占用头（promotion_order_lock.status，迭代 2 #56）：LOCKED → USED / RELEASED。RELEASED 带墓碑期，
 * 墓碑未过期时同一父单再次 lock 返回 PROMO_ORDER_ABORTED，避免关单后迟到的提交重新占用。
 */
public enum OrderLockStatus {
    LOCKED,
    USED,
    RELEASED;

    public static boolean isReleased(String stored) {
        return RELEASED.name().equals(stored);
    }
}
