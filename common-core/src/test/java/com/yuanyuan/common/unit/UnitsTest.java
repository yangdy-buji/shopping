package com.yuanyuan.common.unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 单位换算（中国站设计 §5.5，变更 cn-#24）：单向数值与往返不变。 */
class UnitsTest {

    @Test
    void knownValues() {
        assertThat(Units.ouncesToGrams(new BigDecimal("16.00"))).isEqualByComparingTo("454");
        assertThat(Units.gramsToOunces(new BigDecimal("1000"))).isEqualByComparingTo("35.27");
        assertThat(Units.gramsToPounds(new BigDecimal("1000"))).isEqualByComparingTo("2.205");
        assertThat(Units.poundsToGrams(new BigDecimal("1.000"))).isEqualByComparingTo("454");
        assertThat(Units.centimetersToInches(new BigDecimal("2.54"))).isEqualByComparingTo("1.00");
        assertThat(Units.inchesToCentimeters(new BigDecimal("12.00"))).isEqualByComparingTo("30.5");
    }

    @Test
    void nullsPassThrough() {
        assertThat(Units.gramsToOunces(null)).isNull();
        assertThat(Units.ouncesToGrams(null)).isNull();
        assertThat(Units.gramsToPounds(null)).isNull();
        assertThat(Units.poundsToGrams(null)).isNull();
        assertThat(Units.centimetersToInches(null)).isNull();
        assertThat(Units.inchesToCentimeters(null)).isNull();
    }

    @Test
    void wholeGramsSurviveTheRoundTripThroughBothWeightColumns() {
        for (int g = 0; g <= 50_000; g++) {
            BigDecimal grams = BigDecimal.valueOf(g);
            assertThat(Units.ouncesToGrams(Units.gramsToOunces(grams))).isEqualByComparingTo(grams);
            assertThat(Units.poundsToGrams(Units.gramsToPounds(grams))).isEqualByComparingTo(grams);
        }
    }

    @Test
    void tenthsOfACentimetreSurviveTheRoundTripThroughInches() {
        for (int mm = 0; mm <= 30_000; mm++) {
            BigDecimal cm = BigDecimal.valueOf(mm, 1);
            assertThat(Units.inchesToCentimeters(Units.centimetersToInches(cm))).isEqualByComparingTo(cm);
        }
    }
}
