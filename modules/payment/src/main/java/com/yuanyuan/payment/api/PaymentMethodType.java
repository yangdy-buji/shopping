package com.yuanyuan.payment.api;

/**
 * 支付方式（设计在 payment.spi；放在本模块 api 供交易、web-buyer 使用——它们不能依赖渠道模块，channel-payment.api 有同名枚举，由本模块映射，变更 #18）。
 * US_BANK_ACCOUNT 仅用于二期商家保证金充值。
 */
public enum PaymentMethodType {
    CARD,
    APPLE_PAY,
    GOOGLE_PAY,
    PAYPAL,
    US_BANK_ACCOUNT
}
