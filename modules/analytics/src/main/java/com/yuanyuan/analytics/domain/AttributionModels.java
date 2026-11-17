package com.yuanyuan.analytics.domain;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 订单归因的三种模型（引流页「来源归因」4，纯函数）：
 * <ul>
 *   <li>LAST_NON_DIRECT（默认）：支付前最后一个非直接访问的触点；全是直接访问时取最后一个；</li>
 *   <li>FIRST：窗口内第一个触点；</li>
 *   <li>LINEAR：窗口内每个触点平均分配，权重和为 1（6 位小数，尾差给最后一个），金额按分向下分摊、尾差给最后一个。</li>
 * </ul>
 * 窗口为 [paidAt − window, paidAt]（含两端）；窗口内没有触点时三种模型各一行、触点为空（source = direct）。
 */
public final class AttributionModels {

    public static final String LAST_NON_DIRECT = "LAST_NON_DIRECT";
    public static final String FIRST = "FIRST";
    public static final String LINEAR = "LINEAR";

    static final int WEIGHT_SCALE = 6;

    private AttributionModels() {}

    /** 触点输入（id 递增，同一时刻按 id 排序）。 */
    public record Touch(long id, Instant occurredAt, boolean direct) {}

    /** 一行归因：touchpointId 为空表示没有触点。 */
    public record Share(String model, Long touchpointId, BigDecimal weight, Money revenue) {}

    public static List<Share> compute(List<Touch> touches, Instant paidAt, Duration window, Money revenue) {
        Instant from = paidAt.minus(window);
        List<Touch> in = touches.stream()
                .filter(t -> !t.occurredAt().isBefore(from) && !t.occurredAt().isAfter(paidAt))
                .sorted(Comparator.comparing(Touch::occurredAt).thenComparingLong(Touch::id))
                .toList();
        List<Share> out = new ArrayList<>();
        if (in.isEmpty()) {
            for (String m : List.of(LAST_NON_DIRECT, FIRST, LINEAR)) {
                out.add(new Share(m, null, BigDecimal.ONE.setScale(WEIGHT_SCALE), revenue));
            }
            return out;
        }
        Touch last = in.getLast();
        for (int i = in.size() - 1; i >= 0; i--) {
            if (!in.get(i).direct()) {
                last = in.get(i);
                break;
            }
        }
        out.add(new Share(LAST_NON_DIRECT, last.id(), BigDecimal.ONE.setScale(WEIGHT_SCALE), revenue));
        out.add(new Share(FIRST, in.getFirst().id(), BigDecimal.ONE.setScale(WEIGHT_SCALE), revenue));
        int n = in.size();
        BigDecimal weight = BigDecimal.ONE.divide(BigDecimal.valueOf(n), WEIGHT_SCALE, RoundingMode.DOWN);
        BigDecimal cents = revenue.amount().divide(BigDecimal.valueOf(n), 2, RoundingMode.DOWN);
        BigDecimal weightSum = BigDecimal.ZERO;
        BigDecimal amountSum = BigDecimal.ZERO;
        for (int i = 0; i < n; i++) {
            BigDecimal w = i == n - 1 ? BigDecimal.ONE.subtract(weightSum).setScale(WEIGHT_SCALE) : weight;
            BigDecimal a = i == n - 1 ? revenue.amount().subtract(amountSum) : cents;
            weightSum = weightSum.add(w);
            amountSum = amountSum.add(a);
            out.add(new Share(LINEAR, in.get(i).id(), w, Money.of(a, revenue.currency())));
        }
        return out;
    }
}
