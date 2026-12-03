package com.yuanyuan.spi.payment;

/** 支付方式（与平台 channel-payment 的 PaymentMethodType 同名常量）。 */
public enum MethodType {
    CARD,
    APPLE_PAY,
    GOOGLE_PAY,
    PAYPAL,
    US_BANK_ACCOUNT,
    /** 微信支付（契约 1.1，中国站 cn-#7）。 */
    WECHAT_PAY,
    /** 支付宝（契约 1.1，中国站 cn-#7）。 */
    ALIPAY
}
