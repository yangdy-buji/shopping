package com.yuanyuan.payment.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 把结算单应付商家的钱摊到各笔冻结的子单上（iteration-5 #1071）。纯函数。
 *
 * <p>先让每笔子单付给商家它自己的应得额；调账、以前订单的退款这类不属于任何子单的差额，再依次摊到还有余地的子单上。
 * 余地受两头限制：不能超过这笔冻结的钱，也不能让平台分走的超过渠道允许的比例。
 */
public final class SplitAllocation {

    private SplitAllocation() {}

    /**
     * @param target 这笔子单本来应付商家的钱
     * @param min 至少要给商家多少（渠道限制平台最多分走的比例）
     * @param max 最多能给商家多少（冻结的全部）
     */
    public record Slot(BigDecimal target, BigDecimal min, BigDecimal max) {}

    /** @return 各子单付给商家的金额，与入参同序；摊不下为空，要人工处理 */
    public static Optional<List<BigDecimal>> allocate(BigDecimal total, List<Slot> slots) {
        List<BigDecimal> out = new ArrayList<>();
        BigDecimal left = total;
        for (Slot x : slots) {
            BigDecimal v = x.target().max(x.min()).min(x.max());
            out.add(v);
            left = left.subtract(v);
        }
        for (int i = 0; i < out.size() && left.signum() != 0; i++) {
            Slot x = slots.get(i);
            BigDecimal v = out.get(i).add(left).max(x.min()).min(x.max());
            left = left.subtract(v.subtract(out.get(i)));
            out.set(i, v);
        }
        return left.signum() == 0 ? Optional.of(List.copyOf(out)) : Optional.empty();
    }
}
