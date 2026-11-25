package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 报价金额：单价 4 位小数，行小计 HALF_UP 到 2 位，总计为小计之和。 */
class QuoteMathTest {

    @ParameterizedTest
    @CsvSource({
        "0.085, 5000, 425.00",
        "0.0001, 1, 0.00",
        "0.0050, 1, 0.01",
        "0.0049, 1, 0.00",
        "1.2345, 3, 3.70",
        "0.3333, 100, 33.33",
        "1000000, 1000000000, 1000000000000000.00",
        "0, 10, 0.00"
    })
    void lineTotals(String price, long quantity, String expected) {
        assertThat(QuoteMath.lineTotal(new BigDecimal(price), quantity, Money.USD))
                .isEqualTo(Money.usd(expected));
    }

    @Test
    void totalIsTheSumOfRoundedLines() {
        Money line = QuoteMath.lineTotal(new BigDecimal("0.0149"), 1, Money.USD);
        assertThat(QuoteMath.total(List.of(line, line, line), Money.USD)).isEqualTo(Money.usd("0.03"));
        assertThat(QuoteMath.total(List.of(), Money.USD)).isEqualTo(Money.usd("0"));
    }

    @Test
    void pricesWithMoreThanFourDecimalsAreRejectedNotRounded() {
        assertThat(QuoteMath.validUnitPrice(new BigDecimal("0.0851"))).isTrue();
        assertThat(QuoteMath.validUnitPrice(new BigDecimal("0.08510"))).isTrue();
        assertThat(QuoteMath.validUnitPrice(new BigDecimal("0.08511"))).isFalse();
        assertThat(QuoteMath.validUnitPrice(new BigDecimal("-0.01"))).isFalse();
        assertThat(QuoteMath.validUnitPrice(new BigDecimal("1000000.0001"))).isFalse();
        assertThat(QuoteMath.validUnitPrice(null)).isFalse();
    }

    @Test
    void quantitiesArePositiveIntegers() {
        assertThat(QuoteMath.validQuantity(1)).isTrue();
        assertThat(QuoteMath.validQuantity(0)).isFalse();
        assertThat(QuoteMath.validQuantity(-1)).isFalse();
        assertThat(QuoteMath.validQuantity(QuoteMath.MAX_QUANTITY + 1)).isFalse();
    }
}
