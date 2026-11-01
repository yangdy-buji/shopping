package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 运费按重量分摊到拆单分组（交易“计价流水线”OrderPromotionStep：每个“卖家 + 配送方 + 配送方式”算一次运费，按重量分摊到其下各分组，
 * 多仓不重复收费；专题“价格与金额一致性”§4.3）。用 {@link Allocator}，尾差按分组顺序确定落点。
 */
public final class FreightSplitter {

    private FreightSplitter() {}

    /**
     * @param total 该“卖家 + 配送方 + 配送方式”的运费（不能为负）
     * @param groups 同一组运费下的分组（按此顺序落尾差）
     * @param lines 计价行（取 weightLb × 数量；重量为空按 0）
     * @return groupKey → 分摊运费，顺序同 groups；全部分组重量为 0 时平均分摊
     */
    public static Map<String, Money> byWeight(Money total, List<SplitGroup> groups, List<PriceLine> lines) {
        Objects.requireNonNull(total, "total");
        if (total.isNegative()) {
            throw new IllegalArgumentException("freight must not be negative");
        }
        if (groups.isEmpty()) {
            throw new IllegalArgumentException("groups must not be empty");
        }
        Map<String, PriceLine> byKey = new LinkedHashMap<>();
        for (PriceLine l : lines) {
            byKey.put(l.lineKey(), l);
        }
        List<BigDecimal> weights = new ArrayList<>(groups.size());
        BigDecimal sum = BigDecimal.ZERO;
        for (SplitGroup g : groups) {
            BigDecimal w = BigDecimal.ZERO;
            for (String key : g.lineKeys()) {
                PriceLine l = byKey.get(key);
                if (l != null && l.weightLb() != null) {
                    w = w.add(l.weightLb().multiply(l.quantity().value()));
                }
            }
            weights.add(w);
            sum = sum.add(w);
        }
        if (sum.signum() == 0) {
            weights.replaceAll(w -> BigDecimal.ONE);
        }
        List<Money> parts = Allocator.allocate(total, weights);
        Map<String, Money> result = new LinkedHashMap<>();
        for (int i = 0; i < groups.size(); i++) {
            result.put(groups.get(i).groupKey(), parts.get(i));
        }
        return result;
    }
}
