package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.ai.Usage;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class AiPricingTest {

    static final AiPricing OPUS = new AiPricing(
            new BigDecimal("4.00"), new BigDecimal("20.00"), new BigDecimal("0.20"), new BigDecimal("5.00"));

    @Test
    void costIsTokensTimesUnitPricePerMillion() {
        // 1200 × 4 + 300 × 20 + 1000 × 0.2 + 100 × 5 = 4800 + 6000 + 200 + 500 = 11500 → 0.0115
        assertThat(OPUS.cost(new Usage(1200, 300, 1000, 100), BigDecimal.ONE)).isEqualByComparingTo("0.011500");
        assertThat(OPUS.cost(new Usage(1200, 300, 0, 0), new BigDecimal("0.5"))).isEqualByComparingTo("0.005400");
        assertThat(OPUS.cost(Usage.ZERO, BigDecimal.ONE).scale()).isEqualTo(6);
    }

    @Test
    void estimateCountsInputOnly() {
        assertThat(OPUS.estimateInput(4000, BigDecimal.ONE)).isEqualByComparingTo("0.004000");
        assertThat(OPUS.estimateInput(1, BigDecimal.ONE)).isEqualByComparingTo("0.000004");
    }

    @Test
    void maxTakesEachComponent() {
        AiPricing haiku = new AiPricing(
                new BigDecimal("0.10"), new BigDecimal("30"), new BigDecimal("0.01"), new BigDecimal("0.125"));
        AiPricing m = OPUS.max(haiku);
        assertThat(m.input()).isEqualByComparingTo("4.00");
        assertThat(m.output()).isEqualByComparingTo("30");
    }
}
