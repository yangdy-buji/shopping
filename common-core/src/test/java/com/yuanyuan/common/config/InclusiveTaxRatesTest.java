package com.yuanyuan.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.Currency;
import org.junit.jupiter.api.Test;

class InclusiveTaxRatesTest {

    static final Currency CNY = Currency.getInstance("CNY");

    @Test
    void parsesCodesAndShippingAndLooksUpCaseInsensitively() {
        InclusiveTaxRates r = InclusiveTaxRates.parse(" 1090511010000000000=0.13 , shipping=0.09,,P0000000=0 ");
        assertThat(r.rateOf("1090511010000000000")).contains(new BigDecimal("0.13"));
        assertThat(r.rateOf("p0000000")).contains(new BigDecimal("0"));
        assertThat(r.shippingRate()).contains(new BigDecimal("0.09"));
        assertThat(r.rateOf(null)).isEmpty();
        assertThat(r.rateOf("  ")).isEmpty();
        assertThat(r.rateOf("999")).isEmpty();
        assertThat(InclusiveTaxRates.parse("").asMap()).isEmpty();
        assertThat(InclusiveTaxRates.parse(null).shippingRate()).isEmpty();
    }

    @Test
    void rejectsMalformedOrOutOfRange() {
        assertThatThrownBy(() -> InclusiveTaxRates.parse("abc")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InclusiveTaxRates.parse("A=")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InclusiveTaxRates.parse("A=0.3")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InclusiveTaxRates.parse("A=-0.01")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> InclusiveTaxRates.parse("A=x")).isInstanceOf(NumberFormatException.class);
    }

    @Test
    void includedTaxIsGrossTimesRateOverOnePlusRateRoundedHalfUp() {
        // 113.00 × 0.13 / 1.13 = 13.00
        assertThat(InclusiveTaxRates.includedTax(Money.of("113.00", CNY), new BigDecimal("0.13")))
                .isEqualTo(Money.of("13.00", CNY));
        // 99.90 × 0.13 / 1.13 = 11.4929… → 11.49
        assertThat(InclusiveTaxRates.includedTax(Money.of("99.90", CNY), new BigDecimal("0.13")))
                .isEqualTo(Money.of("11.49", CNY));
        // 10.00 × 0.09 / 1.09 = 0.8256… → 0.83
        assertThat(InclusiveTaxRates.includedTax(Money.of("10.00", CNY), new BigDecimal("0.09")))
                .isEqualTo(Money.of("0.83", CNY));
        // 小规模 1%：1.00 × 0.01 / 1.01 = 0.0099 → 0.01
        assertThat(InclusiveTaxRates.includedTax(Money.of("1.00", CNY), new BigDecimal("0.01")))
                .isEqualTo(Money.of("0.01", CNY));
        assertThat(InclusiveTaxRates.includedTax(Money.of("0", CNY), new BigDecimal("0.13")))
                .isEqualTo(Money.zero(CNY));
        assertThat(InclusiveTaxRates.includedTax(Money.of("50.00", CNY), BigDecimal.ZERO))
                .isEqualTo(Money.zero(CNY));
    }
}
