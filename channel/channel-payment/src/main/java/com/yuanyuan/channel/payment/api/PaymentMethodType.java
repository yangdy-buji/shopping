package com.yuanyuan.channel.payment.api;

/**
 * 渠道支付方式（支付“Provider SPI”）。payment.api 另有同名枚举：payment 的调用方（交易、web-buyer）不能依赖渠道模块，两边各自定义，
 * 由 payment 映射（变更 #18）。US_BANK_ACCOUNT 仅用于二期商家保证金充值。
 */
public enum PaymentMethodType {
    CARD,
    APPLE_PAY,
    GOOGLE_PAY,
    PAYPAL,
    US_BANK_ACCOUNT,
    /** 微信支付（支付契约 1.1，中国站 cn-#7）。 */
    WECHAT_PAY,
    /** 支付宝（支付契约 1.1，中国站 cn-#7）。 */
    ALIPAY
}
