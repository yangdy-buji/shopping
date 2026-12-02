package com.yuanyuan.channel.tax.domain;

import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按规则计算各子单的州规定费用（REGULATORY_FEE）。Stripe Tax 与降级两条路径都用同一套规则，结果确定、可热调（变更 #54）。
 * 只对有发货地的分组（实物配送）计；分组需含应税商品（优惠后金额 > 0 且税码不免税），门槛按 {@link RegulatoryFeeRule#minTaxableAmount()}。
 */
public final class RegulatoryFees {

    private RegulatoryFees() {}

    /** @return groupKey → (费用代码 → 金额)；无费用的分组不在其中 */
    public static Map<String, Map<String, Money>> compute(
            TaxRequest request, List<RegulatoryFeeRule> rules, FallbackRates rates, LocalDate businessDate) {
        Map<String, Map<String, Money>> result = new LinkedHashMap<>();
        String state = request.shipTo() == null ? null : request.shipTo().state();
        for (RegulatoryFeeRule rule : rules) {
            if (!rule.appliesTo(state, businessDate)) {
                continue;
            }
            List<TaxGroup> qualifying = new ArrayList<>();
            Money orderTaxable = Money.zero(
                    request.groups().isEmpty()
                            ? SiteContext.currency()
                            : FallbackTaxCalculator.currencyOf(request.groups().getFirst()));
            for (TaxGroup g : request.groups()) {
                Money taxable = taxableGoods(g, rates);
                if (g.shipFrom() != null && taxable.isPositive()) {
                    qualifying.add(g);
                    orderTaxable = orderTaxable.plus(taxable);
                }
            }
            if (qualifying.isEmpty()) {
                continue;
            }
            if (rule.scope() == RegulatoryFeeRule.Scope.ORDER) {
                if (!orderTaxable.lessThan(rule.minTaxableAmount())) {
                    put(result, qualifying.getFirst().groupKey(), rule);
                }
            } else {
                for (TaxGroup g : qualifying) {
                    if (!taxableGoods(g, rates).lessThan(rule.minTaxableAmount())) {
                        put(result, g.groupKey(), rule);
                    }
                }
            }
        }
        return result;
    }

    private static Money taxableGoods(TaxGroup g, FallbackRates rates) {
        Money sum = Money.zero(FallbackTaxCalculator.currencyOf(g));
        for (TaxLine l : g.lines()) {
            sum = sum.plus(FallbackTaxCalculator.taxableBase(l, rates));
        }
        return sum;
    }

    private static void put(Map<String, Map<String, Money>> result, String groupKey, RegulatoryFeeRule rule) {
        result.computeIfAbsent(groupKey, k -> new LinkedHashMap<>()).merge(rule.code(), rule.amount(), Money::plus);
    }
}
