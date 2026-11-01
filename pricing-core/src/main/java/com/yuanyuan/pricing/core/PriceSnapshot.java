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
