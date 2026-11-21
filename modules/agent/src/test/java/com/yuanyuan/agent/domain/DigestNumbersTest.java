package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 经营日报的数字格式与双重校验（平台 SPI 计划 N3 步骤 4，设计变更 platform-spi #556）。 */
class DigestNumbersTest {

    @Test
    void formatsMoneyPercentAndCounts() {
        assertThat(DigestNumbers.money(Money.usd("1234.5"))).isEqualTo("$1,234.50");
        assertThat(DigestNumbers.money(null)).isEqualTo("$0.00");
        assertThat(DigestNumbers.percent(new BigDecimal("0.1250"))).isEqualTo("12.50%");
        assertThat(DigestNumbers.percent(null)).isEqualTo("n/a");
        assertThat(DigestNumbers.count(12345)).isEqualTo("12,345");
    }

    @Test
    void groundedOnlyWhenEveryNumberIsInTheInput() {
        List<String> input = List.of("$1,234.50", "12.50%", "3", "n/a");
        assertThat(DigestNumbers.grounded(
                        List.of("GMV reached $1,234.50 with 3 orders", "Refund rate 12.5% over 7 days"),
                        input,
                        List.of("7")))
                .isTrue();
        assertThat(DigestNumbers.grounded(List.of("GMV grew 15%"), input, List.of("7")))
                .isFalse();
        assertThat(DigestNumbers.grounded(List.of("Orders were 4"), input, List.of()))
                .isFalse();
        assertThat(DigestNumbers.grounded(List.of("No refunds worth noting"), input, List.of()))
                .isTrue();
    }
}
