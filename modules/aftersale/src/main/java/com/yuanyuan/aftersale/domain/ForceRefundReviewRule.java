package com.yuanyuan.aftersale.domain;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 强制退款双人复核规则（迭代 4 #123；专题 10 §4“运营强制退款超过 $500 需双人复核”、支付“资金操作复核”：复核人 ≠ 发起人）。
 *
 * <p>按同一订单累计判定（已执行 + 待复核 + 本次）：防止把一笔大额强制退款拆成多笔小额绕过阈值。严格大于阈值才需复核（“超过 $500”）。
 */
public final class ForceRefundReviewRule {

    public static final BigDecimal DEFAULT_THRESHOLD = new BigDecimal("500.00");

    private ForceRefundReviewRule() {}

    /**
     * @param amount 本次估算金额
     * @param orderForcedTotal 该订单已执行与待复核的强制退款累计（不含本次）
     * @param threshold 阈值；为空或为负按默认 500.00
     */
    public static boolean needsReview(BigDecimal amount, BigDecimal orderForcedTotal, BigDecimal threshold) {
        BigDecimal t = threshold == null || threshold.signum() < 0 ? DEFAULT_THRESHOLD : threshold;
        BigDecimal total = nz(amount).add(nz(orderForcedTotal));
        return total.compareTo(t) > 0;
    }

    /** 复核人须不同于发起人。 */
    public static boolean canReview(long requestedBy, long reviewerId) {
        return !Objects.equals(requestedBy, reviewerId);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
