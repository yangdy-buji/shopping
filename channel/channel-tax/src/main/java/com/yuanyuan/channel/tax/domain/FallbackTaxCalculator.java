package com.yuanyuan.channel.tax.domain;

import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.Allocator;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 降级估算（迭代 2 决定 #2；非功能与安全基线 §4）：按收货州基础税率计税。每个分组 Σ 应税基数 × 税率 只舍入一次（HALF_UP 到分），
 * 再用 {@link Allocator} 按应税基数分到各行，保证行税之和 = 分组税；运费在“运费随商品计税”的州按同一税率单独舍入。
 * 结果 estimated = true、无 calculationId（订单打标 tax_estimated，事后由补算任务用 Stripe Tax 重算并提交）。
 */
public final class FallbackTaxCalculator {

    private FallbackTaxCalculator() {}

    /** 行的应税基数：优惠后金额（amount − discount，不小于 0）；免税税码为 0。 */
    public static Money taxableBase(TaxLine line, FallbackRates rates) {
        if (!rates.taxable(line.taxCode())) {
            return Money.zero(line.amount().currency());
        }
        Money net = line.discount() == null ? line.amount() : line.amount().minus(line.discount());
        return net.isNegative() ? Money.zero(net.currency()) : net;
    }

    /**
     * @throws BizException CHANNEL_TAX_UNAVAILABLE 收货州不在备用税率表中
     */
    public static GroupTax quote(TaxAddress shipTo, TaxGroup group, FallbackRates rates) {
        BigDecimal rate = rates.rate(shipTo.state(), shipTo.zip())
                .orElseThrow(() -> new BizException(
                        TaxError.CHANNEL_TAX_UNAVAILABLE, TaxError.CHANNEL_TAX_UNAVAILABLE.defaultMessage()));
        List<BigDecimal> bases = new ArrayList<>(group.lines().size());
        BigDecimal sum = BigDecimal.ZERO;
        for (TaxLine l : group.lines()) {
            BigDecimal b = taxableBase(l, rates).amount();
            bases.add(b);
            sum = sum.add(b);
        }
        Map<String, Money> byLine = new LinkedHashMap<>();
        Currency currency = currencyOf(group);
        Money groupTax = Money.of(sum.multiply(rate).setScale(2, RoundingMode.HALF_UP), currency);
        if (sum.signum() > 0) {
            List<Money> parts = Allocator.allocate(groupTax, bases);
            for (int i = 0; i < group.lines().size(); i++) {
                byLine.put(group.lines().get(i).lineRef(), parts.get(i));
            }
        } else {
            for (TaxLine l : group.lines()) {
                byLine.put(l.lineRef(), Money.zero(currency));
            }
        }
        Money freight = group.freightAmount() == null ? Money.zero(currency) : group.freightAmount();
        Money freightTax = rates.freightTaxable(shipTo.state()) && freight.isPositive()
                ? Money.of(freight.amount().multiply(rate).setScale(2, RoundingMode.HALF_UP), currency)
                : Money.zero(currency);
        return new GroupTax(group.groupKey(), null, byLine, freightTax, Map.of(), true, null);
    }

    /** 按请求币种算（中国站设计 §5.1 第 4 条，cn-#1）：取分组里第一个金额的币种，没有金额时取站点币种。 */
    static Currency currencyOf(TaxGroup group) {
        for (TaxLine l : group.lines()) {
            if (l.amount() != null) {
                return l.amount().currency();
            }
        }
        return group.freightAmount() != null ? group.freightAmount().currency() : SiteContext.currency();
    }
}
