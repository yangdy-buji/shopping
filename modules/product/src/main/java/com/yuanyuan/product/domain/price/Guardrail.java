package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.GuardrailHit;
import com.yuanyuan.product.api.GuardrailScope;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 价格护栏（价格模型“价格护栏与审批”）。低于最低价或高于最高价直接拒绝；其余命中项由调用方决定二次确认或审批。
 * 只作用于买家支付的价格（REGULAR、SALE）。百分比用 BigDecimal 计算，比较前保留 4 位小数。
 */
public record Guardrail(
        GuardrailScope scope,
        long scopeId,
        Money minPrice,
        Money maxPrice,
        BigDecimal maxDropPct,
        BigDecimal maxRisePct,
        BigDecimal minMarginPct,
        boolean requireApproval) {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** 没有任何护栏配置时的空护栏（不拦截）。 */
    public static Guardrail none() {
        return new Guardrail(GuardrailScope.GLOBAL, 0, null, null, null, null, null, false);
    }

    /**
     * @param oldPrice 当前标准售价；首次设价时为空，不判断涨跌幅
     * @param cost 单位成本；没有时不判断成本与毛利
     */
    public List<GuardrailHit> evaluate(Money oldPrice, Money newPrice, Money cost) {
        List<GuardrailHit> hits = new ArrayList<>();
        if (minPrice != null && newPrice.lessThan(minPrice)) {
            hits.add(GuardrailHit.BELOW_MIN);
        }
        if (maxPrice != null && newPrice.greaterThan(maxPrice)) {
            hits.add(GuardrailHit.ABOVE_MAX);
        }
        if (oldPrice != null && oldPrice.isPositive()) {
            BigDecimal changePct = pct(newPrice.amount().subtract(oldPrice.amount()), oldPrice.amount());
            if (maxDropPct != null && changePct.negate().compareTo(maxDropPct) > 0) {
                hits.add(GuardrailHit.DROP_OVER_LIMIT);
            }
            if (maxRisePct != null && changePct.compareTo(maxRisePct) > 0) {
                hits.add(GuardrailHit.RISE_OVER_LIMIT);
            }
        }
        if (cost != null) {
            if (newPrice.lessThan(cost)) {
                hits.add(GuardrailHit.BELOW_COST);
            }
            if (minMarginPct != null && newPrice.isPositive()) {
                BigDecimal margin = pct(newPrice.amount().subtract(cost.amount()), newPrice.amount());
                if (margin.compareTo(minMarginPct) < 0) {
                    hits.add(GuardrailHit.MARGIN_TOO_LOW);
                }
            }
        }
        return List.copyOf(hits);
    }

    /** 命中项中是否有拦截类（价格不能保存）。 */
    public static boolean blocks(Collection<GuardrailHit> hits) {
        return hits.stream().anyMatch(GuardrailHit::blocking);
    }

    /**
     * 就近匹配：OFFER，其次 CATEGORY，最后 GLOBAL；都没有时为 {@link #none()}。
     *
     * @param categoryId offer 所属类目；未知时为空，跳过 CATEGORY
     */
    public static Guardrail nearest(Collection<Guardrail> candidates, long offerId, Long categoryId) {
        return find(candidates, GuardrailScope.OFFER, offerId)
                .or(() -> categoryId == null ? Optional.empty() : find(candidates, GuardrailScope.CATEGORY, categoryId))
                .or(() -> find(candidates, GuardrailScope.GLOBAL, 0))
                .orElse(none());
    }

    private static Optional<Guardrail> find(Collection<Guardrail> candidates, GuardrailScope scope, long scopeId) {
        return candidates.stream()
                .filter(g -> g.scope == scope && g.scopeId == scopeId)
                .findFirst();
    }

    /** part / base × 100，保留 4 位小数。 */
    static BigDecimal pct(BigDecimal part, BigDecimal base) {
        return part.multiply(HUNDRED).divide(base, 4, RoundingMode.HALF_UP);
    }
}
