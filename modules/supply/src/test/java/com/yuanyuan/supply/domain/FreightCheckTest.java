package com.yuanyuan.supply.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.supply.domain.FreightCheck.Option;
import com.yuanyuan.supply.domain.FreightCheck.Verdict;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 运费预询价与付款前判定（平台 SPI 计划 S3c，platform-spi #348）。 */
class FreightCheckTest {

    static final BigDecimal PCT = new BigDecimal("0.10");
    static final BigDecimal MIN = new BigDecimal("1.00");

    @Test
    void choosesCheapestWithinMaxDaysElseCheapestOverall() {
        List<Option> options = List.of(
                new Option("USPS+", Money.usd("5.10"), 5),
                new Option("CJPacket Slow", Money.usd("2.10"), 20),
                new Option("CJPacket US", Money.usd("3.20"), 7));
        assertThat(FreightCheck.choose(options, 10)).map(Option::code).hasValue("CJPacket US");
        assertThat(FreightCheck.choose(options, 3)).map(Option::code).hasValue("CJPacket Slow");
        assertThat(FreightCheck.choose(List.of(), 10)).isEmpty();
        // 同价取更快的
        assertThat(FreightCheck.choose(
                        List.of(new Option("B", Money.usd("3.00"), 9), new Option("A", Money.usd("3.00"), 4)), 10))
                .map(Option::code)
                .hasValue("A");
    }

    @Test
    void freightLimitUsesPercentWithAbsoluteFloor() {
        assertThat(FreightCheck.freightLimit(Money.usd("3.74"), PCT, MIN)).isEqualTo(Money.usd("4.74"));
        assertThat(FreightCheck.freightLimit(Money.usd("25.00"), PCT, MIN)).isEqualTo(Money.usd("27.50"));
        assertThat(FreightCheck.freightLimit(Money.usd("0.00"), PCT, MIN)).isEqualTo(Money.usd("1.00"));
        assertThat(FreightCheck.freightLimit(Money.usd("4.00"), new BigDecimal("-1"), null))
                .isEqualTo(Money.usd("4.00"));
    }

    @Test
    void judgesGoodsAndFreightSeparatelyWhenSplitIsKnown() {
        Money goodsMax = Money.usd("6.51");
        Money freightMax = Money.usd("4.74");
        // 都在限内
        assertThat(FreightCheck.judge(Money.usd("9.94"), Optional.of(Money.usd("3.74")), goodsMax, freightMax))
                .isEqualTo(Verdict.OK);
        // 运费超容差：总额仍在两者之和内，分开判定照样拦
        assertThat(FreightCheck.judge(Money.usd("11.04"), Optional.of(Money.usd("4.84")), goodsMax, freightMax))
                .isEqualTo(Verdict.FREIGHT_ABOVE_MAX);
        // 货款超上限
        assertThat(FreightCheck.judge(Money.usd("10.75"), Optional.of(Money.usd("3.74")), goodsMax, freightMax))
                .isEqualTo(Verdict.GOODS_ABOVE_MAX);
    }

    @Test
    void judgesTotalAgainstSumWhenSplitIsUnknown() {
        Money goodsMax = Money.usd("6.51");
        Money freightMax = Money.usd("4.74");
        assertThat(FreightCheck.judge(Money.usd("11.25"), Optional.empty(), goodsMax, freightMax))
                .isEqualTo(Verdict.OK);
        assertThat(FreightCheck.judge(Money.usd("11.26"), Optional.empty(), goodsMax, freightMax))
                .isEqualTo(Verdict.PRICE_ABOVE_MAX);
    }
}
