package com.yuanyuan.cs.domain;

import com.yuanyuan.cs.api.CompensationType;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

/**
 * 赔付审批级别（设计 §3.4）：按 compensation_approval_rule 找第一个 max_amount ≥ 金额（含）的级别；没有匹配规则（非安抚类型或超出全部上限）一律第 3 级；
 * 安抚赔付同一买家 30 天内累计（含本笔，不含驳回与取消）超过 $100 自动升一级，最高 3 级。
 */
public final class ApprovalPolicy {

    public static final BigDecimal GOODWILL_30D_LIMIT = new BigDecimal("100.00");
    public static final int MAX_LEVEL = 3;

    /** 规则行（已按类型与出资方过滤、状态 ACTIVE）。 */
    public record Rule(BigDecimal maxAmount, int level) {}

    private ApprovalPolicy() {}

    public static int level(CompensationType type, BigDecimal amount, List<Rule> rules, BigDecimal goodwill30dBefore) {
        int level = rules.stream()
                .sorted(Comparator.comparing(Rule::maxAmount))
                .filter(r -> amount.compareTo(r.maxAmount()) <= 0)
                .map(Rule::level)
                .findFirst()
                .orElse(MAX_LEVEL);
        if (type == CompensationType.GOODWILL) {
            BigDecimal total = (goodwill30dBefore == null ? BigDecimal.ZERO : goodwill30dBefore).add(amount);
            if (total.compareTo(GOODWILL_30D_LIMIT) > 0) {
                level = Math.min(MAX_LEVEL, level + 1);
            }
        }
        return Math.max(1, Math.min(MAX_LEVEL, level));
    }
}
