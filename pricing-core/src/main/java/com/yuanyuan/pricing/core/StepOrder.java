package com.yuanyuan.pricing.core;

/**
 * 计价步骤顺序（交易“计价流水线（Java）”）。步骤实现可在交易模块（需调用商品、库存、营销、履约、税务渠道的步骤）或本库（纯计算步骤）。
 * 迭代 2 营销只接空实现：ORDER_PROMOTION / GIFT / COUPON / SHIPPING_PROMOTION 步骤保留位置，quote 结果为空。
 */
public final class StepOrder {

    private StepOrder() {}

    /** offer 在售、一期可售、配送限制、服务可提供。 */
    public static final int OFFER_CHECK = 3;
    /** 单笔上限与每人周期限购（只计 GOODS 行）。 */
    public static final int LIMIT_CHECK = 5;
    /** 有效单价，生成 ITEM_PRICE 明细。 */
    public static final int BASE_PRICE = 10;
    /** 拆单分组：发货仓、配送方式、发货地。 */
    public static final int SPLIT = 20;
    /** 营销 quote（一次）+ 满减；同时批量取基础运费供运费优惠计算。 */
    public static final int ORDER_PROMOTION = 30;
    /** 赠品行（原价入账 + 等额 GIFT_PROMO）。 */
    public static final int GIFT = 35;
    /** 优惠券分摊；DISPLAY / CART 到此为止。 */
    public static final int COUPON = 40;
    /** 基础运费明细（按分组落账）。 */
    public static final int FREIGHT = 50;
    /** 满包邮或运费券。 */
    public static final int SHIPPING_PROMOTION = 55;
    /** 税与州规定费用（REGULATORY_FEE）。 */
    public static final int TAX = 60;
    /** 汇总与恒等式校验；SUBMIT 遇阻断警告拒绝。 */
    public static final int SUMMARY = 90;
}
