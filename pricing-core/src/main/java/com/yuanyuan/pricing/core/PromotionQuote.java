package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.util.List;

/**
 * 营销 quote 结果的计价视图（由交易把 promotion.api 的 QuoteResult 映射而来；本库不依赖营销模块）。
 * 满减、券的行级分摊由营销用 {@link Allocator} 算好，计价只落账并在汇总步骤校验“分摊之和 = 优惠总额”。迭代 2 营销为空实现，各列表为空。
 *
 * @param quoteId 营销试算 ID，存入计价快照
 * @param promotionVersionDigest 命中活动与券模板 version 的摘要，SUBMIT 与快照比对变化原因
 */
public record PromotionQuote(
        List<LineAllocation> lineAllocations,
        List<GroupAllocation> freightAllocations,
        List<GiftLine> giftLines,
        Money totalDiscount,
        String quoteId,
        String promotionVersionDigest) {

    /**
     * @param component ORDER_PROMO / COUPON / GIFT_PROMO（金额为正数的优惠额，落账时取负）
     * @param refType PROMOTION / COUPON
     * @param purpose 仅 COUPON：MARKETING / COMPENSATION
     */
    public record LineAllocation(
            String lineKey,
            AmountComponent component,
            String refType,
            String refId,
            Money amount,
            String bearer,
            String purpose) {}

    /** 运费优惠（SHIPPING_PROMO），按分组；金额为正数的优惠额。 */
    public record GroupAllocation(String groupKey, String refType, String refId, Money amount, String bearer) {}

    /** 赠品行：以 unitValue 原价入账，再用等额 GIFT_PROMO 冲为 0。 */
    public record GiftLine(
            String giftLineKey,
            long promotionId,
            long offerId,
            Quantity quantity,
            Money unitValue,
            List<String> triggerLineKeys,
            String bearer) {}
}
