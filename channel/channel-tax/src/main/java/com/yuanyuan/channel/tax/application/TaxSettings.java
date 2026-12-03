package com.yuanyuan.channel.tax.application;

import com.yuanyuan.channel.tax.domain.FallbackRates;
import com.yuanyuan.channel.tax.domain.RegulatoryFeeRule;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.InclusiveTaxRates;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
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
 *   <li>{@value #STRIPE_COOLDOWN}：Stripe Tax 计价不可用后多久内不再调用、直接降级估算，默认 60 秒，0 = 不冷却（UAT E32，变更 iteration-5 #751）</li>
 * </ul>
 * 解析结果按原始字符串缓存；解析失败记错误日志并沿用上一次的有效值（启动时为空表）。
 */
@Component
public class TaxSettings {

    private static final Logger log = LoggerFactory.getLogger(TaxSettings.class);

    public static final String RATES = "tax.fallback.state-rates";
    /** JSON 对象 {州: {邮编前缀: 税率百分数}}（变更 iteration-5 #538）。 */
    public static final String ZIP_RATES = "tax.fallback.zip-rates";

    public static final String FREIGHT_TAXABLE = "tax.fallback.freight-taxable-states";
    public static final String NONTAXABLE_CODES = "tax.fallback.nontaxable-tax-codes";
    public static final String FALLBACK_ENABLED = "tax.fallback.enabled";
    public static final String FEE_RULES = "tax.regulatory-fee.rules";
    public static final String STRIPE_COOLDOWN = "tax.stripe.failure-cooldown";
    /** JSON 数组 [{state, effectiveDate}]：已登记征税的州（管理后台 #9，变更 iteration-5 #253）。空 = 未维护，备用税率表全部生效。 */
    public static final String REGISTERED_STATES = "tax.registered-states";

    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private final SysConfig config;
    private final JsonMapper json;
    private final Parsed<Map<String, BigDecimal>> rates = new Parsed<>(Map.of());
    private final Parsed<Map<String, Map<String, BigDecimal>>> zipRates = new Parsed<>(Map.of());
    private final Parsed<List<RegulatoryFeeRule>> rules = new Parsed<>(List.of());
    private final Parsed<Map<String, LocalDate>> registered = new Parsed<>(Map.of());
    private final Parsed<InclusiveTaxRates> inclusive = new Parsed<>(InclusiveTaxRates.empty());

    public TaxSettings(SysConfig config, JsonMapper json) {
        this.config = config;
        this.json = json;
    }

    public FallbackRates fallbackRates() {
        return fallbackRates(LocalDate.now(BUSINESS_ZONE));
    }

    /**
     * 已登记州维护后：未登记或未到生效日期的州税率按 0（没有登记不能代收销售税；州仍在表中，不会因“无法估算”拒单）。
     * 未维护（空数组）时不改变原行为。
     */
    FallbackRates fallbackRates(LocalDate today) {
        Map<String, BigDecimal> stateRates = rates.get(config.getString(RATES, "{}"), this::parseRates);
        Map<String, LocalDate> states =
                registered.get(config.getString(REGISTERED_STATES, "[]"), this::parseRegistered);
        Map<String, Map<String, BigDecimal>> zips =
                zipRates.get(config.getString(ZIP_RATES, "{}"), this::parseZipRates);
        if (!states.isEmpty()) {
            // 未登记州不能代收：邮编前缀同样不生效，否则前缀会绕过州税率的 0
            Map<String, Map<String, BigDecimal>> limitedZips = new LinkedHashMap<>();
            zips.forEach((state, prefixes) -> {
                LocalDate from = states.get(state);
                if (from != null && !from.isAfter(today)) {
                    limitedZips.put(state, prefixes);
                }
            });
            zips = limitedZips;
            Map<String, BigDecimal> limited = new LinkedHashMap<>();
            stateRates.forEach((state, pct) -> {
                LocalDate from = states.get(state);
                limited.put(state, from != null && !from.isAfter(today) ? pct : BigDecimal.ZERO);
            });
            stateRates = limited;
        }
        return new FallbackRates(
                stateRates,
                csv(config.getString(FREIGHT_TAXABLE, ""), true),
                csv(config.getString(NONTAXABLE_CODES, "txcd_00000000"), false),
                zips);
    }

    /** 价内含税的税率表（中国站 cn-#37，运行参数 {@value InclusiveTaxRates#KEY}）；格式错误记错误日志并沿用上一次的有效值（启动时为空表）。 */
    public InclusiveTaxRates inclusiveRates() {
        return inclusive.get(config.getString(InclusiveTaxRates.KEY, ""), InclusiveTaxRates::parse);
    }

    public boolean fallbackEnabled() {
        return config.getBoolean(FALLBACK_ENABLED, true);
    }

    /** 计价时 Stripe Tax 不可用后的冷却时长；解析失败按默认 60 秒，负数按 0。 */
    public Duration stripeCooldown() {
        try {
            Duration d = config.getDuration("tax.stripe.failure-cooldown", Duration.ofSeconds(60));
            return d.isNegative() ? Duration.ZERO : d;
        } catch (RuntimeException e) {
            log.error("invalid {}, use default 60s: {}", STRIPE_COOLDOWN, e.getMessage());
            return Duration.ofSeconds(60);
        }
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

    Map<String, Map<String, BigDecimal>> parseZipRates(String raw) {
        Map<String, Map<String, BigDecimal>> m = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> state : json.readTree(raw).properties()) {
            Map<String, BigDecimal> prefixes = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> e : state.getValue().properties()) {
                BigDecimal pct = new BigDecimal(e.getValue().asString());
                if (!e.getKey().matches("\\d{1,5}") || pct.signum() < 0 || pct.compareTo(BigDecimal.valueOf(25)) > 0) {
                    throw new IllegalArgumentException("zip rate out of range for " + state.getKey());
                }
                prefixes.put(e.getKey(), pct);
            }
            m.put(state.getKey().toUpperCase(Locale.ROOT), Map.copyOf(prefixes));
        }
        return Map.copyOf(m);
    }

    Map<String, LocalDate> parseRegistered(String raw) {
        Map<String, LocalDate> m = new LinkedHashMap<>();
        for (JsonNode n : json.readTree(raw)) {
            m.put(required(n, "state").toUpperCase(Locale.ROOT), LocalDate.parse(required(n, "effectiveDate")));
        }
        return Map.copyOf(m);
    }

    List<RegulatoryFeeRule> parseRules(String raw) {
        List<RegulatoryFeeRule> list = new ArrayList<>();
        for (JsonNode n : json.readTree(raw)) {
            list.add(new RegulatoryFeeRule(
                    required(n, "code"),
                    required(n, "state").toUpperCase(Locale.ROOT),
                    Money.of(required(n, "amount"), SiteContext.currency()),
                    RegulatoryFeeRule.Scope.valueOf(n.path("scope").asString("ORDER")),
                    Money.of(n.path("minTaxableAmount").asString("0"), SiteContext.currency()),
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
