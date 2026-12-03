package com.yuanyuan.payment.api;

/**
 * 支付方式（设计在 payment.spi；放在本模块 api 供交易、web-buyer 使用——它们不能依赖渠道模块，channel-payment.api 有同名枚举，由本模块映射，变更 #18）。
 * US_BANK_ACCOUNT 仅用于二期商家保证金充值。
 *
 * <p>NONE：内部方式，没有渠道（零元单“无需支付”，provider = internal，变更 iteration-5 #781）；只由 {@link PaymentApi#settleWithoutCharge}
 * 写入，不映射到渠道枚举、不参与路由、不能发起渠道支付或退款。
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
    ALIPAY,
    NONE
}
