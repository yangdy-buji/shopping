package com.yuanyuan.fulfillment.domain;

/**
 * 商家配送发货后的揽收检查（delivery_order.pickup_check_status 存字符串；履约“商家配送”）：
 * 发货 72 小时无揽收 REMINDED（提醒商家），120 小时仍无 SUSPECTED_FAKE（疑似虚假发货，发 TrackingNotActivated）；首条揽收轨迹置 PICKED_UP。
 */
public enum PickupCheckStatus {
    NONE,
    REMINDED,
    SUSPECTED_FAKE,
    PICKED_UP
}
