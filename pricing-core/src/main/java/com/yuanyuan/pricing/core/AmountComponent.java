package com.yuanyuan.pricing.core;

/**
 * 金额构成：order_amount_detail.type、order_refund_detail.component 与售后 aftersale_refund_split.component 共用（专题“价格与金额一致性”§4.3）。
 * 设计放在 trade.api.model；因 {@link ComponentBalance} 引用它而本库不能依赖交易模块，实现放在本库，交易 api 直接复用（迭代 2 设计变更 #10）。
 */
public enum AmountComponent {
    /** 行，正：有效单价 × 数量；赠品行为赠品原价。 */
    ITEM_PRICE,
    /** 子单，正：基础运费。 */
    FREIGHT,
    /** 行 / 子单，正：行税额；运费税记在子单级（itemId 为空，TaxProvider 运费行 lineRef = SHIPPING:{子单号}）。 */
    TAX,
    /** 行，负：满减，分摊到参与的行。 */
    ORDER_PROMO,
    /** 行，负：商品券，分摊到适用的行。 */
    COUPON,
    /** 行，负：赠品行的 100% 冲减。 */
    GIFT_PROMO,
    /** 子单，负：满额包邮或运费券。 */
    SHIPPING_PROMO,
    /** 子单，正：州规定向买家收取的费用（如科罗拉多零售配送费），不参与优惠分摊。 */
    REGULATORY_FEE,
    /** 行，负：单品直降（二期）。 */
    ITEM_PROMO
}
