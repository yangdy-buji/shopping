package com.yuanyuan.spi.instant;

/** 配送单的标准状态。{@link #ACCEPTED} 等可以倒退回 {@link #PENDING}（骑手取消后重新派单）。 */
public enum InstantStatus {
    /** 已下单，等骑手接单。 */
    PENDING,
    /** 骑手已接单，正在去门店。 */
    ACCEPTED,
    /** 骑手已到店。 */
    ARRIVED,
    /** 骑手已取货，配送中。 */
    DELIVERING,
    /** 已送达。 */
    DELIVERED,
    /** 没送成，已退回门店。 */
    RETURNED,
    /** 已取消。 */
    CANCELLED,
    /** 服务商下单失败。 */
    FAILED;

    /** 不会再变的状态。 */
    public boolean terminal() {
        return this == DELIVERED || this == RETURNED || this == CANCELLED || this == FAILED;
    }
}
