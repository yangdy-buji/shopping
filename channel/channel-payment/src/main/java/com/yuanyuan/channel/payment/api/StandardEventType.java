package com.yuanyuan.channel.payment.api;

/**
 * 标准渠道事件类型；payment 只处理标准事件，不认识任何渠道的原始事件名。ChannelPaymentEvent.type 为本枚举的名称（事件库不依赖模块）。
 * 二期 Connect 类型（CONNECTED_ACCOUNT_UPDATED、TRANSFER_*、PAYOUT_*）随结算加入。
 */
public enum StandardEventType {
    PAYMENT_PROCESSING,
    PAYMENT_SUCCEEDED,
    PAYMENT_FAILED,
    PAYMENT_CANCELED,
    REFUND_SUCCEEDED,
    REFUND_FAILED,
    REFUND_UPDATED,
    DISPUTE_OPENED,
    DISPUTE_UPDATED,
    DISPUTE_FUNDS_WITHDRAWN,
    DISPUTE_FUNDS_REINSTATED,
    DISPUTE_CLOSED,
    /** 早期欺诈预警：未出库则自动全额退款。 */
    EARLY_FRAUD_WARNING,
    /** 卡信息自动更新。 */
    PAYMENT_METHOD_UPDATED
}
