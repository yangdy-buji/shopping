package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 供应维 v2：供应商历史缺货率与纠纷率（平台 SPI X4，设计变更 platform-spi #660）。 */
class ScoreModelSupplierHistoryTest {

    static ScoreModel.Inputs inputs() {
        return ScoreModelTest.inputs(3);
    }

    @Test
    void withoutHistorySupplyEqualsTheV1Formula() {
        ScoreModel.Dimension d = ScoreModel.supply(inputs());
        assertThat(d.score()).isEqualByComparingTo("88.00");
        assertThat(d.basisKey()).isEqualTo("SELECTION_BASIS.supply");
        assertThat(ScoreModel.supply(inputs().withSupplier(null)).score()).isEqualByComparingTo("88.00");
    }

    @Test
    void cleanHistoryKeepsAndBadHistoryLowersTheSupplyScore() {
        // 库存 1000（1.0）、5 天（0.76）：0.35 + 0.266 + 0.30 × 可靠性
        ScoreModel.Dimension clean = ScoreModel.supply(
                inputs().withSupplier(new ScoreModel.SupplierRecord(40, BigDecimal.ZERO, BigDecimal.ZERO)));
        assertThat(clean.score()).isEqualByComparingTo("91.60");
        assertThat(clean.basisKey()).isEqualTo("SELECTION_BASIS.supply.history");
        assertThat(clean.basisArgs()).containsExactly("1000", "5", "40", "0", "0");
        // 缺货 10%（一半的 0.5）、纠纷 10%（满）→ 可靠性 1 − 0.25 − 0.5 = 0.25
        ScoreModel.Dimension bad = ScoreModel.supply(inputs().withSupplier(
                        new ScoreModel.SupplierRecord(40, new BigDecimal("0.10"), new BigDecimal("0.10"))));
        assertThat(bad.score()).isEqualByComparingTo("69.10");
        assertThat(bad.basisArgs()).containsExactly("1000", "5", "40", "10", "10");
        // 比率超过上限按上限计（可靠性不低于 0）
        ScoreModel.Dimension worst = ScoreModel.supply(inputs().withSupplier(
                        new ScoreModel.SupplierRecord(40, new BigDecimal("0.90"), new BigDecimal("0.90"))));
        assertThat(worst.score()).isEqualByComparingTo("61.60");
    }

    @Test
    void historyCarriesThroughCompetitorRescoreAndVersionIsV2() {
        ScoreModel.Inputs in =
                inputs().withSupplier(new ScoreModel.SupplierRecord(40, BigDecimal.ZERO, BigDecimal.ZERO));
        assertThat(in.withCompetitorPrices(java.util.List.of(new BigDecimal("20")))
                        .supplier())
                .isEqualTo(in.supplier());
        assertThat(ScoreWeights.MODEL_VERSION).isEqualTo("v2");
        ScoreModel.Score s = ScoreModel.score(in, ScoreWeights.defaults());
        assertThat(s.dimension(ScoreWeights.SUPPLY).orElseThrow().score()).isEqualByComparingTo("91.60");
    }
}
