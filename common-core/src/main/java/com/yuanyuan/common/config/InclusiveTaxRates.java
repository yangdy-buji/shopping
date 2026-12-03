package com.yuanyuan.common.config;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 价内含税的税率表（中国站 §5.8，变更 cn-#10、#37）：运行参数 {@value #KEY}，逗号分隔的 {@code 税收分类编码=税率}，税率写小数（{@code 0.13}），
 * 运费用键 {@value #SHIPPING}。例：{@code 1090511010000000000=0.13,SHIPPING=0.09}。
 *
 * <p>不设缺省税率：税率取决于中国实体是一般纳税人还是小规模纳税人（设计 §7 第 9 项），没配的税码不能上架、不能结算。税务计价（channel-tax）
 * 与商品上架判定（product）读同一份表，口径一致。
 */
public final class InclusiveTaxRates {

    /** 运行参数键。 */
    public static final String KEY = "tax.cn-inclusive.rates";

    /** 运费税率的键。 */
    public static final String SHIPPING = "SHIPPING";

    private static final BigDecimal MAX_RATE = new BigDecimal("0.25");

    private final Map<String, BigDecimal> rates;

    private InclusiveTaxRates(Map<String, BigDecimal> rates) {
        this.rates = Collections.unmodifiableMap(rates);
    }

    /** 读当前运行参数；格式错误抛 {@link IllegalArgumentException}（调用方记日志并按没配处理）。 */
    public static InclusiveTaxRates from(SysConfig config) {
        return parse(config.getString(KEY, ""));
    }

    /** 解析 {@code 编码=税率,…}；空白忽略，税率须在 [0, 0.25]。 */
    public static InclusiveTaxRates parse(String raw) {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        if (raw != null) {
            for (String part : raw.split(",")) {
                String kv = part.strip();
                if (kv.isEmpty()) {
                    continue;
                }
                int i = kv.indexOf('=');
                if (i <= 0 || i == kv.length() - 1) {
                    throw new IllegalArgumentException(KEY + ": expected code=rate, got " + kv);
                }
                String code = kv.substring(0, i).strip().toUpperCase(Locale.ROOT);
                BigDecimal rate = new BigDecimal(kv.substring(i + 1).strip());
                if (rate.signum() < 0 || rate.compareTo(MAX_RATE) > 0) {
                    throw new IllegalArgumentException(KEY + ": rate out of range for " + code);
                }
                m.put(code, rate);
            }
        }
        return new InclusiveTaxRates(m);
    }

    /** 空表（没配或格式错误时用）。 */
    public static InclusiveTaxRates empty() {
        return new InclusiveTaxRates(new LinkedHashMap<>());
    }

    /** 税码的税率；税码为空或没配时为空。 */
    public Optional<BigDecimal> rateOf(String taxCode) {
        if (taxCode == null || taxCode.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(rates.get(taxCode.strip().toUpperCase(Locale.ROOT)));
    }

    /** 运费税率；没配时为空。 */
    public Optional<BigDecimal> shippingRate() {
        return Optional.ofNullable(rates.get(SHIPPING));
    }

    public Map<String, BigDecimal> asMap() {
        return rates;
    }

    /** 价内税额 = 含税金额 × 税率 ÷ (1 + 税率)，四舍五入到分；币种沿用金额自己的。 */
    public static Money includedTax(Money gross, BigDecimal rate) {
        if (gross.amount().signum() <= 0 || rate.signum() == 0) {
            return Money.zero(gross.currency());
        }
        BigDecimal tax = gross.amount().multiply(rate).divide(BigDecimal.ONE.add(rate), 2, RoundingMode.HALF_UP);
        return Money.of(tax, gross.currency());
    }
}
