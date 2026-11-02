package com.yuanyuan.fulfillment.domain;

/**
 * 发货单的 FTC 延迟通知状态（delivery_order.delay_notice_status 存字符串；履约“发货时效承诺与延迟”）：
 * NONE 未通知、SENT 已通知待回复（期间不重复通知）、BUYER_AGREED 买家同意或视为同意、CANCELLED 买家拒绝 / 未同意而取消。
 */
public enum DelayNoticeStatus {
    NONE,
    SENT,
    BUYER_AGREED,
    CANCELLED
}
