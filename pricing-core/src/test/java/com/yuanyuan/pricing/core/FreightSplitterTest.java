package com.yuanyuan.pricing.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 运费按重量分摊：交易 OrderPromotionStep 原先的内联实现改为复用本类（iteration-4 #285）。这里保留原内联算法作对照，
 * 随机输入下两者逐分组相同（包括全 0 重量平均分摊、无重量行、尾差落点）。差异仅在找不到行时：原实现抛异常，本类跳过；
 * OrderPromotionStep 的分组行都在上下文中，不会走到这一分支。
 */
class FreightSplitterTest {

    static PriceLine line(String key, BigDecimal weight, int qty) {
        return new PriceLine(
                key,
                1L,
                1L,
                1L,
                null,
                ItemType.GOODS,
                null,
                null,
                null,
                null,
                Quantity.of(qty),
                FulfillmentType.PHYSICAL,
                null,
                null,
                weight,
                Money.usd("1.00"),
                Money.usd("1.00"),
                "LIST",
                1);
    }

    /** 原 OrderPromotionStep 内联实现（迭代 2–4）。 */
    static Map<String, Money> legacy(Money total, List<SplitGroup> groups, Map<String, PriceLine> lines) {
        List<BigDecimal> weights = new ArrayList<>();
        for (SplitGroup g : groups) {
            BigDecimal w = BigDecimal.ZERO;
            for (String key : g.lineKeys()) {
                PriceLine l = lines.get(key);
                if (l.weightLb() != null) {
                    w = w.add(l.weightLb().multiply(l.quantity().value()));
                }
            }
            weights.add(w);
        }
        if (weights.stream().allMatch(w -> w.signum() == 0)) {
            weights.replaceAll(w -> BigDecimal.ONE);
        }
        List<Money> parts = Allocator.allocate(total, weights);
        Map<String, Money> out = new LinkedHashMap<>();
        for (int i = 0; i < groups.size(); i++) {
            out.put(groups.get(i).groupKey(), parts.get(i));
        }
        return out;
    }

    static SplitGroup group(String key, List<String> lines) {
        return new SplitGroup(key, 1L, FulfillmentType.PHYSICAL, 1L, "94621", "CA", null, "STANDARD", lines);
    }

    @Test
    void matchesTheFormerInlineAllocation() {
        Random rnd = new Random(42);
        for (int round = 0; round < 500; round++) {
            int groupCount = 1 + rnd.nextInt(4);
            Map<String, PriceLine> lines = new LinkedHashMap<>();
            List<SplitGroup> groups = new ArrayList<>();
            for (int g = 0; g < groupCount; g++) {
                List<String> keys = new ArrayList<>();
                int n = 1 + rnd.nextInt(3);
                for (int i = 0; i < n; i++) {
                    String key = "G" + g + "L" + i;
                    int pick = rnd.nextInt(4);
                    BigDecimal w =
                            pick == 0 ? null : pick == 1 ? BigDecimal.ZERO : BigDecimal.valueOf(rnd.nextInt(5000), 2);
                    lines.put(key, line(key, w, 1 + rnd.nextInt(3)));
                    keys.add(key);
                }
                groups.add(group("G" + g, keys));
            }
            Money total = Money.usd(BigDecimal.valueOf(rnd.nextInt(5000), 2).toPlainString());
            assertThat(FreightSplitter.byWeight(total, groups, List.copyOf(lines.values())))
                    .as("round %d", round)
                    .containsExactlyEntriesOf(legacy(total, groups, lines));
        }
    }

    @Test
    void allZeroWeightsSplitEvenlyWithRemainderOnFirstGroups() {
        List<SplitGroup> groups = List.of(group("A", List.of("a")), group("B", List.of("b")), group("C", List.of("c")));
        List<PriceLine> lines = List.of(line("a", null, 1), line("b", BigDecimal.ZERO, 1), line("c", null, 2));
        Map<String, Money> parts = FreightSplitter.byWeight(Money.usd("10.00"), groups, lines);
        assertThat(parts.values().stream().reduce(Money.zero(), Money::plus)).isEqualTo(Money.usd("10.00"));
        assertThat(parts)
                .containsExactlyEntriesOf(legacy(
                        Money.usd("10.00"), groups, Map.of("a", lines.get(0), "b", lines.get(1), "c", lines.get(2))));
    }
}
