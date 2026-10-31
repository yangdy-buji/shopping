package com.yuanyuan.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class QuantityTest {

    @Test
    void normalizesScale() {
        assertThat(Quantity.of("2.000")).isEqualTo(Quantity.of(2));
        assertThat(Quantity.of("2.000").hashCode()).isEqualTo(Quantity.of(2).hashCode());
        assertThat(Quantity.of("100").isWhole()).isTrue();
        assertThat(Quantity.of("1E+2")).isEqualTo(Quantity.of(100));
        assertThat(Quantity.of("1.250").toString()).isEqualTo("1.25");
    }

    @Test
    void supportsUpToThreeDecimals() {
        assertThat(Quantity.of("0.125").isWhole()).isFalse();
        assertThatThrownBy(() -> Quantity.of("0.1255")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void arithmeticAndComparison() {
        assertThat(Quantity.of(3).minus(Quantity.of(5)).isNegative()).isTrue();
        assertThat(Quantity.of(3).plus(Quantity.of("0.5"))).isEqualTo(Quantity.of("3.5"));
        assertThat(Quantity.of(3).compareTo(Quantity.of(2))).isPositive();
        assertThat(Quantity.of(7).longValueExact()).isEqualTo(7);
        assertThatThrownBy(() -> Quantity.of("1.5").longValueExact()).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void rejectsOverflow() {
        assertThatThrownBy(() -> Quantity.of("1000000000000000")).isInstanceOf(IllegalArgumentException.class);
    }
}
