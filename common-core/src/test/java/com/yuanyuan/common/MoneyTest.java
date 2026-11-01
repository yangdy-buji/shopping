package com.yuanyuan.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Currency;
import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void scalesToTwoDecimalsHalfUp() {
        assertThat(Money.usd("19.995").amount()).isEqualByComparingTo("20.00");
        assertThat(Money.usd("19.994").amount()).isEqualByComparingTo("19.99");
        assertThat(Money.usd("-0.005").amount()).isEqualByComparingTo("-0.01");
        assertThat(Money.usd("5").amount().scale()).isEqualTo(2);
    }

    @Test
    void equalityIgnoresInputScale() {
        assertThat(Money.usd("1.5")).isEqualTo(Money.usd("1.50"));
        assertThat(Money.usd("1.5").hashCode()).isEqualTo(Money.usd("1.500").hashCode());
    }

    @Test
    void arithmetic() {
        Money a = Money.usd("10.10");
        Money b = Money.usd("0.20");
        assertThat(a.plus(b)).isEqualTo(Money.usd("10.30"));
        assertThat(b.minus(a)).isEqualTo(Money.usd("-9.90"));
        assertThat(b.minus(a).isNegative()).isTrue();
        assertThat(Money.usd("3.33").times(3)).isEqualTo(Money.usd("9.99"));
        assertThat(Money.usd("10.00").times(new BigDecimal("0.0725"))).isEqualTo(Money.usd("0.73"));
        assertThat(a.negate()).isEqualTo(Money.usd("-10.10"));
        assertThat(Money.zero().isZero()).isTrue();
    }

    @Test
    void noFloatingPointDrift() {
        Money sum = Money.zero();
        for (int i = 0; i < 10; i++) {
            sum = sum.plus(Money.usd("0.10"));
        }
        assertThat(sum).isEqualTo(Money.usd("1.00"));
    }

    @Test
    void comparison() {
        Money a = Money.usd("1.00");
        Money b = Money.usd("2.00");
        assertThat(a.lessThan(b)).isTrue();
        assertThat(b.greaterThan(a)).isTrue();
        assertThat(a.min(b)).isEqualTo(a);
        assertThat(a.max(b)).isEqualTo(b);
    }

    @Test
    void rejectsUnsupportedCurrency() {
        assertThatThrownBy(() -> Money.of(BigDecimal.ONE, Currency.getInstance("EUR")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNulls() {
        assertThatThrownBy(() -> new Money(null, Money.USD)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Money(BigDecimal.ONE, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Money.usd("1").plus(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsOverflowOfDecimal18_2() {
        assertThat(Money.usd("9999999999999999.99").amount()).isEqualByComparingTo("9999999999999999.99");
        assertThatThrownBy(() -> Money.usd("10000000000000000.00")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void plainStringForApi() {
        assertThat(Money.usd("19.9").toPlainString()).isEqualTo("19.90");
        assertThat(Money.usd("1E+2").toPlainString()).isEqualTo("100.00");
        assertThat(Money.usd("19.9").toString()).isEqualTo("19.90 USD");
    }
}
