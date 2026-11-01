package com.yuanyuan.channel.tax.domain;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 备用税率表（迭代 2 决定 #2：Stripe Tax 不可用时按州基础销售税率估算；运行参数可热调）。只含州级基础税率，不含县市等地方税，
 * 所以估算通常低于实际，差额由平台承担（设计“价格与金额一致性”§4.3 TAX）。
 *
 * @param statePercent 州代码（大写）→ 税率百分数（如 CA → 7.25）；无销售税的州须以 0 列出，不在表中的州视为无法估算
 * @param freightTaxableStates 运费随商品计税的州（估算时运费按同一税率计税）
 * @param nontaxableTaxCodes 估算时视为免税的商品税码（如 Stripe 的 txcd_00000000 Nontaxable）
 */
public record FallbackRates(
        Map<String, BigDecimal> statePercent, Set<String> freightTaxableStates, Set<String> nontaxableTaxCodes) {

    public FallbackRates {
        statePercent = Map.copyOf(statePercent);
        freightTaxableStates = Set.copyOf(freightTaxableStates);
        nontaxableTaxCodes = Set.copyOf(nontaxableTaxCodes);
    }

    public static FallbackRates empty() {
        return new FallbackRates(Map.of(), Set.of(), Set.of());
    }

    /** 税率（小数，如 0.0725）；州不在表中为空。 */
    public Optional<BigDecimal> rate(String state) {
        if (state == null) {
            return Optional.empty();
        }
        BigDecimal pct = statePercent.get(state.toUpperCase(Locale.ROOT));
        return pct == null ? Optional.empty() : Optional.of(pct.movePointLeft(2));
    }

    public boolean freightTaxable(String state) {
        return state != null && freightTaxableStates.contains(state.toUpperCase(Locale.ROOT));
    }

    public boolean taxable(String taxCode) {
        return taxCode == null || !nontaxableTaxCodes.contains(taxCode);
    }
}
