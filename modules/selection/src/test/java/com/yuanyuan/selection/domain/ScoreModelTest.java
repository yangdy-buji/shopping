package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 六维打分（平台 SPI X2 验收：权重和 = 1、置信系数三档、score_version 随权重变化）。 */
class ScoreModelTest {

    static ScoreModel.Inputs inputs(int sources) {
        return new ScoreModel.Inputs(
                new BigDecimal("0.80"),
                6,
                sources,
                new BigDecimal("1.20"),
                new BigDecimal("0.40"),
                4,
                new BigDecimal("0.45"),
                new BigDecimal("9.00"),
                new BigDecimal("0.30"),
                1000,
                5,
                8,
                List.of(),
                new BigDecimal("19.99"),
                true,
                true,
                Set.of(),
                false);
    }

    @Test
    void defaultWeightsSumToOne() {
        ScoreWeights w = ScoreWeights.defaults();
        assertThat(w.sum()).isEqualByComparingTo("1.00");
        assertThat(w.weight(ScoreWeights.PROFIT)).isEqualByComparingTo("0.25");
        assertThat(w.fallback()).isFalse();
    }

    @Test
    void invalidWeightsFallBackToDefaults() {
        Map<String, BigDecimal> m = new LinkedHashMap<>(ScoreWeights.defaults().weights());
        m.put(ScoreWeights.DEMAND, new BigDecimal("0.50"));
        ScoreWeights w = ScoreWeights.of(m);
        assertThat(w.fallback()).isTrue();
        assertThat(w.sum()).isEqualByComparingTo("1.00");
        m.remove(ScoreWeights.FIT);
        assertThat(ScoreWeights.of(m).fallback()).isTrue();
    }

    @Test
    void scoreVersionChangesWithWeights() {
        String v1 = ScoreWeights.defaults().version();
        assertThat(v1).startsWith("sv-").hasSize(15);
        assertThat(ScoreWeights.defaults().version()).as("stable").isEqualTo(v1);
        Map<String, BigDecimal> m = new LinkedHashMap<>(ScoreWeights.defaults().weights());
        m.put(ScoreWeights.DEMAND, new BigDecimal("0.25"));
        m.put(ScoreWeights.PROFIT, new BigDecimal("0.20"));
        ScoreWeights changed = ScoreWeights.of(m);
        assertThat(changed.fallback()).isFalse();
        assertThat(changed.version()).isNotEqualTo(v1);
        // 0.2 与 0.20 是同一组权重
        Map<String, BigDecimal> same =
                new LinkedHashMap<>(ScoreWeights.defaults().weights());
        same.put(ScoreWeights.DEMAND, new BigDecimal("0.2"));
        assertThat(ScoreWeights.of(same).version()).isEqualTo(v1);
    }

    @Test
    void confidenceHasThreeLevels() {
        assertThat(Confidence.factor(1)).isEqualByComparingTo("0.70");
        assertThat(Confidence.factor(2)).isEqualByComparingTo("0.85");
        assertThat(Confidence.factor(3)).isEqualByComparingTo("1.00");
        assertThat(Confidence.factor(7)).isEqualByComparingTo("1.00");
        assertThat(Confidence.factor(0)).isEqualByComparingTo("0.70");
        ScoreWeights w = ScoreWeights.defaults();
        ScoreModel.Score one = ScoreModel.score(inputs(1), w);
        ScoreModel.Score three = ScoreModel.score(inputs(3), w);
        assertThat(one.weighted()).isEqualByComparingTo(three.weighted());
        assertThat(one.total())
                .isEqualByComparingTo(
                        three.weighted().multiply(new BigDecimal("0.70")).setScale(2, java.math.RoundingMode.HALF_UP));
        assertThat(three.total()).isEqualByComparingTo(three.weighted());
    }

    @Test
    void totalIsTheWeightedSumOfDimensions() {
        ScoreModel.Score s = ScoreModel.score(inputs(3), ScoreWeights.defaults());
        assertThat(s.dimensions())
                .extracting(ScoreModel.Dimension::code)
                .containsExactlyElementsOf(ScoreWeights.DIMENSIONS);
        BigDecimal sum = BigDecimal.ZERO;
        for (ScoreModel.Dimension d : s.dimensions()) {
            assertThat(d.score()).isBetween(BigDecimal.ZERO, new BigDecimal("100"));
            assertThat(d.basisKey()).startsWith("SELECTION_BASIS.");
            sum = sum.add(ScoreWeights.defaults().weight(d.code()).multiply(d.score()));
        }
        assertThat(s.weighted()).isEqualByComparingTo(sum.setScale(2, java.math.RoundingMode.HALF_UP));
        // 需求 80、利润 = 100 × (0.6 × 0.5 + 0.4 × 0.6) = 54、供应 = 100 × (0.5 × 1 + 0.5 × 0.76) = 88、契合 80
        assertThat(s.dimension(ScoreWeights.DEMAND).orElseThrow().score()).isEqualByComparingTo("80.00");
        assertThat(s.dimension(ScoreWeights.PROFIT).orElseThrow().score()).isEqualByComparingTo("54.00");
        assertThat(s.dimension(ScoreWeights.SUPPLY).orElseThrow().score()).isEqualByComparingTo("88.00");
        assertThat(s.dimension(ScoreWeights.FIT).orElseThrow().score()).isEqualByComparingTo("80.00");
    }

    @Test
    void competitionIsNeutralWithoutPricesAndMovesWithPosition() {
        assertThat(ScoreModel.competition(List.of(), new BigDecimal("19.99")).score())
                .isEqualByComparingTo(ScoreModel.NEUTRAL);
        List<BigDecimal> prices = List.of(new BigDecimal("20.00"), new BigDecimal("30.00"));
        assertThat(ScoreModel.competition(prices, new BigDecimal("19.99")).score())
                .isEqualByComparingTo("90.00");
        assertThat(ScoreModel.competition(prices, new BigDecimal("25.00")).score())
                .isEqualByComparingTo("65.00");
        assertThat(ScoreModel.competition(prices, new BigDecimal("31.00")).score())
                .isEqualByComparingTo("20.00");
        assertThat(ScoreModel.competition(prices, new BigDecimal("40.00")).score())
                .isEqualByComparingTo("10.00");
    }

    @Test
    void oneDaySpikeIsPenalised() {
        ScoreModel.Inputs steady = inputs(3);
        ScoreModel.Inputs spike = new ScoreModel.Inputs(
                steady.demandStrength(),
                6,
                3,
                steady.recentDaily(),
                steady.baseDaily(),
                1,
                steady.marginRate(),
                steady.marginAmount(),
                steady.marginFloor(),
                1000,
                5,
                8,
                List.of(),
                steady.suggestedPrice(),
                true,
                true,
                Set.of(),
                false);
        assertThat(ScoreModel.growth(spike).score())
                .isLessThan(ScoreModel.growth(steady).score());
        ScoreModel.Inputs flat = new ScoreModel.Inputs(
                steady.demandStrength(),
                6,
                3,
                new BigDecimal("0.5"),
                new BigDecimal("0.5"),
                7,
                steady.marginRate(),
                steady.marginAmount(),
                steady.marginFloor(),
                1000,
                5,
                8,
                List.of(),
                steady.suggestedPrice(),
                true,
                true,
                Set.of(),
                false);
        assertThat(ScoreModel.growth(flat).score()).as("no growth is neutral").isEqualByComparingTo("50.00");
    }
}
