package com.yuanyuan.channel.tax.application;

import com.yuanyuan.channel.tax.domain.FallbackRates;
import com.yuanyuan.channel.tax.domain.RegulatoryFeeRule;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 税务运行参数（平台配置的运行参数表，管理后台可热调，本地缓存 30 秒；迭代 2 决定 #2）：
 * <ul>
 *   <li>{@value #RATES}：JSON 对象，州代码 → 州基础税率百分数（字符串，如 "7.25"）</li>
 *   <li>{@value #FREIGHT_TAXABLE}：逗号分隔，运费随商品计税的州</li>
 *   <li>{@value #NONTAXABLE_CODES}：逗号分隔，估算时免税的税码，默认 txcd_00000000</li>
 *   <li>{@value #FALLBACK_ENABLED}：引擎不可用时是否降级估算，默认 true（false 时抛 CHANNEL_TAX_UNAVAILABLE）</li>
 *   <li>{@value #FEE_RULES}：JSON 数组，州规定费用规则（{@link RegulatoryFeeRule}）</li>
 * </ul>
 * 解析结果按原始字符串缓存；解析失败记错误日志并沿用上一次的有效值（启动时为空表）。
 */
@Component
public class TaxSettings {

    private static final Logger log = LoggerFactory.getLogger(TaxSettings.class);

    public static final String RATES = "tax.fallback.state-rates";
    public static final String FREIGHT_TAXABLE = "tax.fallback.freight-taxable-states";
    public static final String NONTAXABLE_CODES = "tax.fallback.nontaxable-tax-codes";
    public static final String FALLBACK_ENABLED = "tax.fallback.enabled";
    public static final String FEE_RULES = "tax.regulatory-fee.rules";

    private final SysConfig config;
    private final JsonMapper json;
    private final Parsed<Map<String, BigDecimal>> rates = new Parsed<>(Map.of());
    private final Parsed<List<RegulatoryFeeRule>> rules = new Parsed<>(List.of());

    public TaxSettings(SysConfig config, JsonMapper json) {
        this.config = config;
        this.json = json;
    }

    public FallbackRates fallbackRates() {
        Map<String, BigDecimal> stateRates = rates.get(config.getString(RATES, "{}"), this::parseRates);
        return new FallbackRates(
                stateRates,
                csv(config.getString(FREIGHT_TAXABLE, ""), true),
                csv(config.getString(NONTAXABLE_CODES, "txcd_00000000"), false));
    }

    public boolean fallbackEnabled() {
        return config.getBoolean(FALLBACK_ENABLED, true);
    }

    public List<RegulatoryFeeRule> feeRules() {
        return rules.get(config.getString(FEE_RULES, "[]"), this::parseRules);
    }

    Map<String, BigDecimal> parseRates(String raw) {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        JsonNode node = json.readTree(raw);
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            BigDecimal pct = new BigDecimal(e.getValue().asString());
            if (pct.signum() < 0 || pct.compareTo(BigDecimal.valueOf(25)) > 0) {
                throw new IllegalArgumentException("rate out of range for " + e.getKey());
            }
            m.put(e.getKey().toUpperCase(Locale.ROOT), pct);
        }
        return Map.copyOf(m);
    }

    List<RegulatoryFeeRule> parseRules(String raw) {
        List<RegulatoryFeeRule> list = new ArrayList<>();
        for (JsonNode n : json.readTree(raw)) {
            list.add(new RegulatoryFeeRule(
                    required(n, "code"),
                    required(n, "state").toUpperCase(Locale.ROOT),
                    Money.usd(required(n, "amount")),
                    RegulatoryFeeRule.Scope.valueOf(n.path("scope").asString("ORDER")),
                    Money.usd(n.path("minTaxableAmount").asString("0")),
                    date(n, "effectiveFrom"),
                    date(n, "effectiveTo")));
        }
        return List.copyOf(list);
    }

    private static String required(JsonNode n, String field) {
        String v = n.path(field).asString("");
        if (v.isBlank()) {
            throw new IllegalArgumentException("missing " + field);
        }
        return v;
    }

    private static LocalDate date(JsonNode n, String field) {
        String v = n.path(field).asString("");
        return v.isBlank() ? null : LocalDate.parse(v);
    }

    private static Set<String> csv(String raw, boolean upper) {
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> upper ? s.toUpperCase(Locale.ROOT) : s)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 按原始字符串缓存解析结果。 */
    static final class Parsed<T> {
        private volatile String raw;
        private volatile T value;

        Parsed(T initial) {
            this.value = initial;
        }

        T get(String current, Function<String, T> parser) {
            if (current.equals(raw)) {
                return value;
            }
            synchronized (this) {
                if (!current.equals(raw)) {
                    try {
                        value = parser.apply(current);
                    } catch (RuntimeException e) {
                        log.error("invalid tax setting, keep previous value", e);
                    }
                    raw = current;
                }
            }
            return value;
        }
    }
}
