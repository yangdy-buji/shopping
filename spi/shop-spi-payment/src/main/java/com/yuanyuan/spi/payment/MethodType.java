package com.yuanyuan.spi.payment;

/** 支付方式（与平台 channel-payment 的 PaymentMethodType 同名常量）。 */
public enum MethodType {
    CARD,
    APPLE_PAY,
    GOOGLE_PAY,
    PAYPAL,
    US_BANK_ACCOUNT
}
