package com.yuanyuan.spi.payment;

/** 支付能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code PaymentProviderTck} 校验）。 */
public enum PaymentCapability {
    /** 卡（收款端口）。 */
    CARD,
    /** Apple Pay（卡的钱包形态，收款端口）。 */
    APPLE_PAY,
    /** Google Pay（卡的钱包形态，收款端口）。 */
    GOOGLE_PAY,
    /** PayPal 钱包（收款端口，capture 已批准的钱包订单）。 */
    PAYPAL_WALLET,
    /** 已保存的支付工具（钱包端口的 ensureCustomer / detach）。 */
    SAVED_METHODS,
    /** 退款（退款端口）。 */
    REFUND,
    /** 部分退款（退款端口）。 */
    PARTIAL_REFUND,
    /** 提交拒付证据（拒付端口）。 */
    DISPUTE_EVIDENCE,
    /** 接受拒付（拒付端口）。 */
    DISPUTE_ACCEPT,
    /** 日结算明细（对账端口）。 */
    SETTLEMENT_REPORT,
    /** 事件补拉（对账端口）。 */
    EVENT_BACKFILL,
    /** 钱包类订单（钱包端口的 createWalletOrder / queryWalletOrder）。 */
    WALLET_ORDER,
    /** 微信支付（收款端口；契约 1.1，中国站 cn-#7）。 */
    WECHAT_PAY,
    /** 支付宝（收款端口；契约 1.1，中国站 cn-#7）。 */
    ALIPAY,
    /** 发货信息上传（发货信息端口；契约 1.2，中国站 cn-#36）。 */
    SHIPPING_INFO,
    /** 商家收款账户与转账（商家收款端口；契约 1.4，iteration-5 #1068）。 */
    SELLER_PAYOUT,
    /** 合单支付与分账（分账端口；契约 1.5，iteration-5 #1070）。 */
    SPLIT_SETTLEMENT,
    /** 代商家提交进件资料（进件端口；契约 1.5，#1070）。 */
    SELLER_APPLYMENT
}
