package com.yuanyuan.channel.tax.application;

import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.Inclusive;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.InclusiveTaxRates;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 价内含税：税务的平台默认实现之一（中国站 §5.8，变更 cn-#10、#37），code {@value #CODE}。进程内直接计算，不经运行时、不调外部引擎、不降级：
 * <ul>
 *   <li>应付税额为 0（价格已含税），各行与运费的应付税都返回 0；</li>
 *   <li>按税率表（运行参数 {@value InclusiveTaxRates#KEY}，税收分类编码 → 税率，运费用 {@value InclusiveTaxRates#SHIPPING}）拆出价内税额：
 *       净额 × 税率 ÷ (1 + 税率)，四舍五入到分，放在 {@link Inclusive} 里供订单行与发票用；</li>
 *   <li>不设缺省税率：行的税码为空或没配税率、运费 &gt; 0 而没配运费税率时抛 {@code CHANNEL_TAX_RATE_MISSING}，不能结算（商品上架判定读同一份表，
 *       正常不会走到这里）；</li>
 *   <li>结果不是估算（estimated = false）、没有 calculationId：不提交税务交易，退款时应付税为 0 也不冲回。</li>
 * </ul>
 */
final class CnInclusiveTaxEngineProvider {

    private static final Logger log = LoggerFactory.getLogger(CnInclusiveTaxEngineProvider.class);

    /** 平台默认实现的 code。 */
    static final String CODE = "cn-inclusive";

    private CnInclusiveTaxEngineProvider() {}

    static GroupTax calculate(TaxGroup group, Currency currency, InclusiveTaxRates rates) {
        Money zero = Money.zero(currency);
        Map<String, Money> payable = new LinkedHashMap<>();
        Map<String, Money> included = new LinkedHashMap<>();
        Map<String, BigDecimal> rateByLine = new LinkedHashMap<>();
        for (TaxLine l : group.lines()) {
            BigDecimal rate = rates.rateOf(l.taxCode()).orElseThrow(() -> missing(group, l.lineRef(), l.taxCode()));
            Money net = net(l, zero);
            payable.put(l.lineRef(), zero);
            included.put(l.lineRef(), InclusiveTaxRates.includedTax(net, rate));
            rateByLine.put(l.lineRef(), rate);
        }
        Money freight = group.freightAmount() == null ? zero : group.freightAmount();
        BigDecimal freightRate = rates.shippingRate().orElse(null);
        Money freightTax = zero;
        if (freight.isPositive()) {
            if (freightRate == null) {
                throw missing(group, InclusiveTaxRates.SHIPPING, InclusiveTaxRates.SHIPPING);
            }
            freightTax = InclusiveTaxRates.includedTax(freight, freightRate);
        }
        return new GroupTax(
                group.groupKey(),
                null,
                payable,
                zero,
                Map.of(),
                false,
                null,
                new Inclusive(included, rateByLine, freightTax, freightRate));
    }

    /** 应税净额 = 行金额 − 分摊优惠，不为负。 */
    private static Money net(TaxLine l, Money zero) {
        Money amount = l.amount() == null ? zero : l.amount();
        Money net = l.discount() == null ? amount : amount.minus(l.discount());
        return net.isPositive() ? net : zero;
    }

    private static BizException missing(TaxGroup group, String lineRef, String taxCode) {
        log.error(
                "inclusive tax rate missing, set {}: group={}, line={}, taxCode={}",
                InclusiveTaxRates.KEY,
                group.groupKey(),
                lineRef,
                taxCode);
        return new BizException(TaxError.CHANNEL_TAX_RATE_MISSING, TaxError.CHANNEL_TAX_RATE_MISSING.defaultMessage());
    }
}
