package com.yuanyuan.fulfillment.api;

/** 一次叫骑手的状态（变更 cn-#170）；PENDING 起与渠道推送的状态同名。 */
public enum RiderStatus {
    /** 等系统叫骑手（刚备好，或上次没叫成稍后再试）。 */
    CALLING,
    /** 正在请求服务商。 */
    SENDING,
    /** 请求没有明确结果，可能已经叫到：不能重叫，等推送或门店核实。 */
    UNKNOWN,
    /** 已受理，等骑手接单（骑手取消后重新派单也会回到这里）。 */
    PENDING,
    ACCEPTED,
    ARRIVED,
    /** 骑手已取货。 */
    DELIVERING,
    DELIVERED,
    /** 没送到，已退回门店。 */
    RETURNED,
    CANCELLED,
    /** 没叫成，或服务商报配送失败。 */
    FAILED;

    /** 这一次已经结束，可以换单号重叫。 */
    public boolean ended() {
        return this == DELIVERED || this == RETURNED || this == CANCELLED || this == FAILED;
    }

    /** 服务商已受理、骑手还没取货：可以撤回。 */
    public boolean recallable() {
        return this == PENDING || this == ACCEPTED || this == ARRIVED;
    }
}
