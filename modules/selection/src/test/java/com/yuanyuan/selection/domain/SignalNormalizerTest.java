package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 信号强度归一（平台 SPI X2 验收：分位数边界、来源只有 1 条时）。 */
class SignalNormalizerTest {

    static SignalNormalizer.Observation obs(long id, String source, String metric, String raw) {
        return new SignalNormalizer.Observation(id, source, metric, new BigDecimal(raw));
    }

    static List<BigDecimal> values(String... v) {
        return java.util.Arrays.stream(v).map(BigDecimal::new).toList();
    }

    @Test
    void midRankPercentileWithinSourceAndMetric() {
        Map<String, List<BigDecimal>> history = Map.of(
                SignalNormalizer.key("internal", "COUNT"), values("1", "2", "3", "4"),
                SignalNormalizer.key("youtube", "VIEWS"), values("100", "100000"));
        Map<Long, BigDecimal> s = SignalNormalizer.normalize(
                List.of(
                        obs(1, "internal", "COUNT", "1"),
                        obs(2, "internal", "COUNT", "4"),
                        obs(3, "internal", "COUNT", "3"),
                        obs(4, "youtube", "VIEWS", "100000")),
                history);
        assertThat(s.get(1L)).isEqualByComparingTo("0.1250"); // (0 + 0.5) ÷ 4：最小值
        assertThat(s.get(2L)).isEqualByComparingTo("0.8750"); // (3 + 0.5) ÷ 4：最大值
        assertThat(s.get(3L)).isEqualByComparingTo("0.6250");
        assertThat(s.get(4L)).isEqualByComparingTo("0.7500"); // 另一个来源的尺度不影响
    }

    @Test
    void singleObservationIsNeutral() {
        Map<Long, BigDecimal> s = SignalNormalizer.normalize(
                List.of(obs(1, "websearch", "MENTIONS", "12")),
                Map.of(SignalNormalizer.key("websearch", "MENTIONS"), values("12")));
        assertThat(s.get(1L)).isEqualByComparingTo("0.5000");
        // 历史缺失时按当天计
        assertThat(SignalNormalizer.normalize(List.of(obs(2, "manual", "MENTIONS", "1")), Map.of())
                        .get(2L))
                .isEqualByComparingTo("0.5000");
    }

    @Test
    void ties() {
        Map<Long, BigDecimal> s = SignalNormalizer.normalize(
                List.of(obs(1, "internal", "COUNT", "5")),
                Map.of(SignalNormalizer.key("internal", "COUNT"), values("5", "5", "5", "5")));
        assertThat(s.get(1L)).isEqualByComparingTo("0.5000");
    }

    @Test
    void rankIsInvertedLowerIsHotter() {
        Map<String, List<BigDecimal>> history =
                Map.of(SignalNormalizer.key("vendor", "RANK"), values("1", "50", "100"));
        Map<Long, BigDecimal> s = SignalNormalizer.normalize(
                List.of(obs(1, "vendor", "RANK", "1"), obs(2, "vendor", "RANK", "100")), history);
        assertThat(s.get(1L)).isGreaterThan(s.get(2L));
        assertThat(s.get(1L)).isEqualByComparingTo("0.8333");
    }

    @Test
    void valueMissingFromHistoryIsPlacedByInsertion() {
        Map<Long, BigDecimal> s = SignalNormalizer.normalize(
                List.of(obs(1, "internal", "COUNT", "10")),
                Map.of(SignalNormalizer.key("internal", "COUNT"), values("1", "2", "3")));
        assertThat(s.get(1L)).isEqualByComparingTo("0.8750"); // (3 + 0.5) ÷ 4
    }
}
