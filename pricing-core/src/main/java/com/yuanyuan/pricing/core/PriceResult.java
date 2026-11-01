package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.util.List;
import java.util.Map;

/**
 * 一次计价的结果（SUMMARY 步骤校验后组装）。恒等式：行实付 = 该行全部明细之和；子单实付 = Σ 行实付 + 子单运费实付 + 州规定费用；
 * 父单应付 = Σ 子单实付（专题“价格与金额一致性”§4.3）。
 *
 * @param taxCalculationIds 各子单的税务计算 ID（groupKey → calculationId）；降级估算的分组与 DISPLAY / CART 时不在其中
 * @param quoteId 营销试算 ID
 */
public record PriceResult(
        PricingMode mode,
        List<LineResult> lines,
        List<GroupResult> groups,
        Totals totals,
        List<AmountDetail> details,
        List<PriceWarning> warnings,
        Map<String, String> taxCalculationIds,
        boolean taxEstimated,
        String quoteId,
        String promotionVersionDigest) {

    /** discountAmount 为正数的优惠合计（满减 + 券 + 赠品冲减）；payAmount = itemAmount − discountAmount + taxAmount。 */
    public record LineResult(
            String lineKey,
            ItemType itemType,
            String parentLineKey,
            String groupKey,
            long offerId,
            long productId,
            Money unitPrice,
            Money regularPrice,
            String priceSource,
            long priceVersion,
            Money itemAmount,
            Money discountAmount,
            Money taxAmount,
            Money payAmount) {}

    /** 子单级：freight 基础运费、shippingDiscount 运费优惠（正数）、freightTax 运费税、regulatoryFee 州规定费用、payAmount 子单实付。 */
    public record GroupResult(
            String groupKey,
            long sellerId,
            Money itemAmount,
            Money discount,
            Money freight,
            Money shippingDiscount,
            Money freightTax,
            Money regulatoryFee,
            Money tax,
            Money payAmount) {}

    /** 父单合计；tax 含行税与运费税，不含州规定费用（单列）。 */
    public record Totals(
            Money item,
            Money discount,
            Money freight,
            Money shippingDiscount,
            Money tax,
            Money regulatoryFee,
            Money pay) {}
}
