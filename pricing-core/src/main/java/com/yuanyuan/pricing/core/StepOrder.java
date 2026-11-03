package com.yuanyuan.pricing.core;

/**
 * 计价步骤顺序（交易“计价流水线（Java）”）。步骤实现可在交易模块（需调用商品、库存、营销、履约、税务渠道的步骤）或本库（纯计算步骤）。
 * 迭代 2 营销只接空实现：ORDER_PROMOTION / GIFT / COUPON / SHIPPING_PROMOTION 步骤保留位置，quote 结果为空。
 * （迭代 3 起营销 quote 已接入真实规则，见 iteration-3 #65、#74。）
 *
 * <p>编号约定（变更 iteration-2 #50）：交易步骤占用下列“整数位”，只往上下文写输入（单价、分组、运费、营销 quote、税务结果）；
 * 本库的落账步骤（{@link PostingSteps}）占用“整数位 + 1”（11 / 31 / 36 / 41 / 51 / 56 / 61），读取前一步写入的输入后生成
 * 金额明细 {@link AmountDetail}，最后 {@link SummaryStep}（90）汇总与校验。因此同一类金额总是“先有输入、紧接着落账”，
 * 后续步骤（如券门槛按满减后金额判断、税基按优惠后金额计算）读到的都是已落账的明细。
 *
 * <p>实际执行链（含落账）：3 OFFER_CHECK → 5 LIMIT_CHECK → 10 BASE_PRICE → 11 ITEM_PRICE 落账 → 20 SPLIT → 30 ORDER_PROMOTION
 * （营销 quote + 运费试算与按重量分摊）→ 31 ORDER_PROMO 落账 → 35 GIFT → 36 赠品落账 → 41 COUPON 落账 → 51 FREIGHT 落账 →
 * 56 SHIPPING_PROMO 落账 → 60 TAX → 61 TAX / REGULATORY_FEE 落账 → 90 SUMMARY。
 * 各步骤按 {@link PriceStep#enabledFor(PricingMode)} 决定在 DISPLAY / CART / CONFIRM / SUBMIT 等模式下是否执行
 * （设计：06-交易“计价流水线”表；DISPLAY / CART 只到优惠券，不算运费与税）。
 *
 * <p>与设计的差异：设计中运费由独立的 FreightStep（50）计算；实现把运费试算并入 ORDER_PROMOTION（30），因为营销 quote 的
 * 满包邮 / 运费券需要基础运费作为输入，一次批量取运费可同时供营销与落账使用；50 只剩本库的落账（iteration-2 #50）。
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
