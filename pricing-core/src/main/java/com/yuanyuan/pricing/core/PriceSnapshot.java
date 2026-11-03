package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 计价快照中与金额相关的部分（专题“价格与金额一致性”§4.2）：各行价格版本与单价、营销试算 ID 与活动版本摘要、各子单运费、
 * 税务计算 ID 与计税输入摘要、合计。CONFIRM 每次计算生成，交易连同所选券、运费模板版本存 Redis（键 submitToken，10 分钟）；
 * SUBMIT 全量重算后用 {@link #changesTo} 得出变化原因（TRADE_PRICE_CHANGED 的 details）。快照只用于比对与排查，订单保存 SUBMIT 的结果。
 */
public record PriceSnapshot(
        PricingMode mode,
        Map<String, Long> priceVersions,
        Map<String, Money> unitPrices,
        String quoteId,
        String promotionVersionDigest,
        Map<String, Money> groupFreights,
        Map<String, String> taxCalculationIds,
        boolean taxEstimated,
        String taxInputDigest,
        PriceResult.Totals totals) {

    /** 变化原因：价格变动、行变化（下架 / 赠品 / 服务）、活动或券变化、运费变化、税额变化。 */
    public enum ChangeReason {
        LINES_CHANGED,
        PRICE_CHANGED,
        PROMOTION_CHANGED,
        FREIGHT_CHANGED,
        TAX_CHANGED
    }

    public static PriceSnapshot from(PriceResult r, String taxInputDigest) {
        Map<String, Long> versions = new LinkedHashMap<>();
        Map<String, Money> prices = new LinkedHashMap<>();
        for (PriceResult.LineResult l : r.lines()) {
            versions.put(l.lineKey(), l.priceVersion());
            if (l.unitPrice() != null) {
                prices.put(l.lineKey(), l.unitPrice());
            }
        }
        Map<String, Money> freights = new LinkedHashMap<>();
        for (PriceResult.GroupResult g : r.groups()) {
            freights.put(g.groupKey(), g.freight());
        }
        return new PriceSnapshot(
                r.mode(),
                Map.copyOf(versions),
                Map.copyOf(prices),
                r.quoteId(),
                r.promotionVersionDigest(),
                Map.copyOf(freights),
                r.taxCalculationIds(),
                r.taxEstimated(),
                taxInputDigest,
                r.totals());
    }

    /** 应付总额是否一致（SUBMIT 与前端 expectedPayAmount 之外的第二道比对）。 */
    public boolean samePayAmount(PriceSnapshot latest) {
        return totals.pay().compareTo(latest.totals.pay()) == 0;
    }

    /**
     * 买家看得到的价格是否都没变（提交时比对用，主流做法：任何买家可见的价格项变化都要求重新确认，交易缺陷修复 iteration-4 #285）：
     * 行集合（如赠品增减）、各行单价、合计中的商品金额、优惠、运费、运费优惠、税、州规定费用与应付。
     * 不比价格版本号与活动版本摘要——它们变了但金额都没变时买家看不到差别，不打扰买家；变化原因仍由 {@link #changesTo} 给出。
     */
    public boolean sameBuyerVisible(PriceSnapshot latest) {
        if (!priceVersions.keySet().equals(latest.priceVersions.keySet())) {
            return false;
        }
        for (Map.Entry<String, Money> e : unitPrices.entrySet()) {
            if (!sameMoney(e.getValue(), latest.unitPrices.get(e.getKey()))) {
                return false;
            }
        }
        if (!unitPrices.keySet().equals(latest.unitPrices.keySet())) {
            return false;
        }
        PriceResult.Totals a = totals;
        PriceResult.Totals b = latest.totals;
        return sameMoney(a.item(), b.item())
                && sameMoney(a.discount(), b.discount())
                && sameMoney(a.freight(), b.freight())
                && sameMoney(a.shippingDiscount(), b.shippingDiscount())
                && sameMoney(a.tax(), b.tax())
                && sameMoney(a.regulatoryFee(), b.regulatoryFee())
                && sameMoney(a.pay(), b.pay());
    }

    /** 与最新计算相比的变化原因；为空表示金额与来源都未变化。 */
    public Set<ChangeReason> changesTo(PriceSnapshot latest) {
        Set<ChangeReason> reasons = EnumSet.noneOf(ChangeReason.class);
        if (!priceVersions.keySet().equals(latest.priceVersions.keySet())) {
            reasons.add(ChangeReason.LINES_CHANGED);
        }
        for (Map.Entry<String, Long> e : priceVersions.entrySet()) {
            Long v = latest.priceVersions.get(e.getKey());
            if (v != null
                    && (!v.equals(e.getValue())
                            || !sameMoney(unitPrices.get(e.getKey()), latest.unitPrices.get(e.getKey())))) {
                reasons.add(ChangeReason.PRICE_CHANGED);
            }
        }
        if (!Objects.equals(promotionVersionDigest, latest.promotionVersionDigest)
                || !sameMoney(totals.discount(), latest.totals.discount())
                || !sameMoney(totals.shippingDiscount(), latest.totals.shippingDiscount())) {
            reasons.add(ChangeReason.PROMOTION_CHANGED);
        }
        if (!sameMoney(totals.freight(), latest.totals.freight())) {
            reasons.add(ChangeReason.FREIGHT_CHANGED);
        }
        if (!sameMoney(totals.tax(), latest.totals.tax())
                || !sameMoney(totals.regulatoryFee(), latest.totals.regulatoryFee())) {
            reasons.add(ChangeReason.TAX_CHANGED);
        }
        return reasons;
    }

    private static boolean sameMoney(Money a, Money b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
