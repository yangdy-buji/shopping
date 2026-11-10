package com.yuanyuan.channel.tax.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxLine;
import com.yuanyuan.channel.tax.domain.FallbackRates;
import com.yuanyuan.channel.tax.domain.FallbackTaxCalculator;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 按邮编前缀的备用税率（变更 iteration-5 #538）：优先级、回退、已登记州门控、配置损坏沿用旧值。 */
class ZipFallbackRatesTest {

    final Map<String, String> config = new HashMap<>();
    final SysConfig sysConfig = key -> Optional.ofNullable(config.get(key));
    final TaxSettings settings = new TaxSettings(sysConfig, JsonMapper.builder().build());
    static final LocalDate TODAY = LocalDate.of(2027, 2, 1);

    private static TaxAddress ca(String zip) {
        return new TaxAddress("1 Main", null, "Los Angeles", "CA", zip, "US");
    }

    private static TaxGroup group() {
        return new TaxGroup(
                "g", null, List.of(new TaxLine("A", Quantity.of(1), Money.usd("100.00"), null, "txcd_99999999")), null);
    }

    @Test
    void longestPrefixWinsThenStateThenUnavailable() {
        config.put(TaxSettings.RATES, "{\"CA\":\"7.25\",\"OR\":\"0\"}");
        config.put(
                TaxSettings.ZIP_RATES,
                "{\"CA\":{\"9\":\"8.00\",\"900\":\"9.50\",\"90210\":\"10.25\"},\"OR\":{\"97\":\"1\"}}");
        FallbackRates r = settings.fallbackRates(TODAY);
        assertThat(r.rate("CA", "90210")).contains(new BigDecimal("0.1025"));
        assertThat(r.rate("CA", "90011")).contains(new BigDecimal("0.0950"));
        assertThat(r.rate("CA", "94105")).contains(new BigDecimal("0.0800"));
        assertThat(r.rate("CA", "80000")).contains(new BigDecimal("0.0725"));
        assertThat(r.rate("CA", null)).contains(new BigDecimal("0.0725"));
        assertThat(r.rate("ca", "90011-1234")).contains(new BigDecimal("0.0950"));
        // 前缀不能让不在州表里的州变成可估算
        config.put(TaxSettings.ZIP_RATES, "{\"TX\":{\"75\":\"8.25\"}}");
        assertThat(settings.fallbackRates(TODAY).rate("TX", "75001")).isEmpty();
        // 计算器按邮编取税率
        config.put(TaxSettings.ZIP_RATES, "{\"CA\":{\"900\":\"9.50\"}}");
        assertThat(FallbackTaxCalculator.quote(ca("90011"), group(), settings.fallbackRates(TODAY))
                        .taxByLine())
                .containsEntry("A", Money.usd("9.50"));
        assertThat(FallbackTaxCalculator.quote(ca("94105"), group(), settings.fallbackRates(TODAY))
                        .taxByLine())
                .containsEntry("A", Money.usd("7.25"));
    }

    @Test
    void unregisteredStateIgnoresZipRatesToo() {
        config.put(TaxSettings.RATES, "{\"CA\":\"7.25\",\"NY\":\"4\"}");
        config.put(TaxSettings.ZIP_RATES, "{\"CA\":{\"900\":\"9.50\"},\"NY\":{\"100\":\"8.875\"}}");
        config.put(
                TaxSettings.REGISTERED_STATES,
                "[{\"state\":\"NY\",\"effectiveDate\":\"2027-01-01\"},"
                        + "{\"state\":\"CA\",\"effectiveDate\":\"2027-06-01\"}]");
        FallbackRates r = settings.fallbackRates(TODAY);
        assertThat(r.rate("NY", "10004")).contains(new BigDecimal("0.08875"));
        assertThat(r.rate("CA", "90011")).contains(BigDecimal.ZERO.movePointLeft(2));
        assertThat(settings.fallbackRates(LocalDate.of(2027, 6, 1)).rate("CA", "90011"))
                .contains(new BigDecimal("0.0950"));
    }

    @Test
    void invalidZipConfigKeepsPreviousValue() {
        config.put(TaxSettings.RATES, "{\"CA\":\"7.25\"}");
        config.put(TaxSettings.ZIP_RATES, "{\"CA\":{\"900\":\"9.50\"}}");
        assertThat(settings.fallbackRates(TODAY).rate("CA", "90011")).contains(new BigDecimal("0.0950"));
        config.put(TaxSettings.ZIP_RATES, "{\"CA\":{\"9A\":\"9.50\"}}");
        assertThat(settings.fallbackRates(TODAY).rate("CA", "90011")).contains(new BigDecimal("0.0950"));
        config.put(TaxSettings.ZIP_RATES, "{\"CA\":{\"900\":\"40\"}}");
        assertThat(settings.fallbackRates(TODAY).rate("CA", "90011")).contains(new BigDecimal("0.0950"));
    }

    @Test
    void oldConstructorHasNoZipRates() {
        FallbackRates r =
                new FallbackRates(Map.of("CA", new BigDecimal("7.25")), java.util.Set.of(), java.util.Set.of());
        assertThat(r.rate("CA", "90011")).contains(new BigDecimal("0.0725"));
    }
}
