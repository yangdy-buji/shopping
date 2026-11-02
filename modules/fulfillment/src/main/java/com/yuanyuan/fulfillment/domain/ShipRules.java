package com.yuanyuan.fulfillment.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 承运商与服务选择（履约“承运商与服务选择规则”、shipping_rule）：按优先级取第一条命中的规则（方向、重量区间 (min, max]、地址类型、危险品等级、
 * 长度与长 + 围长上限），再按 FIXED（候选顺序第一个有报价的）或 CHEAPEST（承诺时效内最低价，无满足时效的取最低价）在报价中选定。
 * 危险品：包裹有危险品等级时只命中 hazmatClasses 包含该等级的规则（为空表示不接）；无危险品的包裹不受该列限制。
 * PO Box：UPS 不送 PO Box，候选中去掉 UPS_* 服务；APO / FPO 一期不支持（地址校验已拒绝）。
 */
public final class ShipRules {

    private ShipRules() {}

    public record Rule(
            int priority,
            String direction,
            BigDecimal weightMinOz,
            BigDecimal weightMaxOz,
            List<String> addressTypes,
            List<String> hazmatClasses,
            BigDecimal maxLengthIn,
            BigDecimal maxGirthIn,
            List<String> candidateServices,
            String strategy,
            Integer maxTransitDays,
            boolean enabled) {}

    /** 报价（由渠道报价换算而来）。 */
    public record Quote(String rateId, String carrierCode, String serviceLevel, BigDecimal rate, Integer estDays) {}

    /**
     * @param addressType RESIDENTIAL / COMMERCIAL / PO_BOX
     * @param lengthIn / widthIn / heightIn 可空（无箱规时不校验尺寸）
     */
    public static Optional<Rule> match(
            List<Rule> rules,
            String direction,
            BigDecimal weightOz,
            BigDecimal lengthIn,
            BigDecimal widthIn,
            BigDecimal heightIn,
            String addressType,
            String hazmatClass) {
        List<Rule> sorted = new ArrayList<>(rules);
        sorted.sort(Comparator.comparingInt(Rule::priority));
        for (Rule r : sorted) {
            if (!r.enabled() || !direction.equals(r.direction())) {
                continue;
            }
            boolean aboveMin =
                    r.weightMinOz().signum() == 0 ? weightOz.signum() >= 0 : weightOz.compareTo(r.weightMinOz()) > 0;
            if (!aboveMin || weightOz.compareTo(r.weightMaxOz()) > 0) {
                continue;
            }
            if (r.addressTypes() != null
                    && !r.addressTypes().isEmpty()
                    && addressType != null
                    && !r.addressTypes().contains(addressType)) {
                continue;
            }
            if (hazmatClass != null
                    && (r.hazmatClasses() == null || !r.hazmatClasses().contains(hazmatClass))) {
                continue;
            }
            if (lengthIn != null
                    && r.maxLengthIn() != null
                    && longest(lengthIn, widthIn, heightIn).compareTo(r.maxLengthIn()) > 0) {
                continue;
            }
            if (lengthIn != null
                    && r.maxGirthIn() != null
                    && girth(lengthIn, widthIn, heightIn).compareTo(r.maxGirthIn()) > 0) {
                continue;
            }
            return Optional.of(r);
        }
        return Optional.empty();
    }

    /** 候选服务按地址过滤：PO Box 去掉 UPS。 */
    public static List<String> candidates(Rule rule, boolean poBox) {
        return rule.candidateServices().stream()
                .filter(s -> !poBox || !s.startsWith("UPS"))
                .toList();
    }

    public static Optional<Quote> choose(Rule rule, List<String> candidates, List<Quote> quotes) {
        List<Quote> usable = quotes.stream()
                .filter(q -> candidates.contains(q.serviceLevel()))
                .toList();
        if (usable.isEmpty()) {
            return Optional.empty();
        }
        if ("FIXED".equals(rule.strategy())) {
            for (String c : candidates) {
                Optional<Quote> q =
                        usable.stream().filter(u -> u.serviceLevel().equals(c)).min(Comparator.comparing(Quote::rate));
                if (q.isPresent()) {
                    return q;
                }
            }
            return Optional.empty();
        }
        Optional<Quote> inTime = usable.stream()
                .filter(q ->
                        rule.maxTransitDays() == null || q.estDays() == null || q.estDays() <= rule.maxTransitDays())
                .min(Comparator.comparing(Quote::rate));
        return inTime.isPresent() ? inTime : usable.stream().min(Comparator.comparing(Quote::rate));
    }

    static BigDecimal longest(BigDecimal l, BigDecimal w, BigDecimal h) {
        return l.max(nz(w)).max(nz(h));
    }

    /** 长 + 围长 = 最长边 + 2 ×（另两边之和）。 */
    static BigDecimal girth(BigDecimal l, BigDecimal w, BigDecimal h) {
        BigDecimal sum = l.add(nz(w)).add(nz(h));
        BigDecimal longest = longest(l, w, h);
        return longest.add(sum.subtract(longest).multiply(BigDecimal.TWO));
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
