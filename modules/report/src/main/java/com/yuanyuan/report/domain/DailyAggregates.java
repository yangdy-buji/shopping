package com.yuanyuan.report.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 经营汇总的分摊规则（report_daily_seller_category；通知与统计 §7；变更 iteration-4 #387）。纯函数。
 * 未知类目（商品已删或查不到）记 0。
 */
public final class DailyAggregates {

    private DailyAggregates() {}

    /** 一个商品行：只统计 GOODS（赠品不计 GMV 与件数）。 */
    public record Line(long categoryId, String itemType, BigDecimal quantity, BigDecimal unitPrice) {}

    /** 一个类目的增量；orders / primary 只在主类目上为 1。 */
    public record Increment(
            long categoryId, int orders, BigDecimal units, BigDecimal gmv, BigDecimal paidAmount, boolean primary) {}

    /**
     * 子单付款：gmv、件数按类目汇总；paidNet（实付 − 税 − 州规定费用）按类目原价比例分摊，尾差归主类目；
     * 主类目 = 原价最高的类目（相同取先出现的）。没有 GOODS 行时整单记在类目 0。
     */
    public static List<Increment> forPaid(List<Line> lines, BigDecimal paidNet) {
        Map<Long, BigDecimal[]> byCat = new LinkedHashMap<>();
        for (Line l : lines) {
            if (!"GOODS".equals(l.itemType())) {
                continue;
            }
            BigDecimal qty = z(l.quantity());
            BigDecimal gmv = z(l.unitPrice()).multiply(qty).setScale(2, RoundingMode.HALF_UP);
            BigDecimal[] acc =
                    byCat.computeIfAbsent(l.categoryId(), k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            acc[0] = acc[0].add(qty);
            acc[1] = acc[1].add(gmv);
        }
        BigDecimal net = z(paidNet);
        if (byCat.isEmpty()) {
            return List.of(new Increment(0, 1, BigDecimal.ZERO, BigDecimal.ZERO, net, true));
        }
        long primary = byCat.entrySet().stream()
                .reduce((a, b) -> b.getValue()[1].compareTo(a.getValue()[1]) > 0 ? b : a)
                .orElseThrow()
                .getKey();
        BigDecimal totalGmv = byCat.values().stream().map(v -> v[1]).reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<Long, BigDecimal> share = new LinkedHashMap<>();
        BigDecimal allocated = BigDecimal.ZERO;
        for (Map.Entry<Long, BigDecimal[]> e : byCat.entrySet()) {
            if (e.getKey() == primary) {
                continue;
            }
            BigDecimal s = totalGmv.signum() == 0
                    ? BigDecimal.ZERO
                    : net.multiply(e.getValue()[1]).divide(totalGmv, 2, RoundingMode.DOWN);
            share.put(e.getKey(), s);
            allocated = allocated.add(s);
        }
        share.put(primary, net.subtract(allocated));
        List<Increment> out = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal[]> e : byCat.entrySet()) {
            boolean p = e.getKey() == primary;
            out.add(new Increment(e.getKey(), p ? 1 : 0, e.getValue()[0], e.getValue()[1], share.get(e.getKey()), p));
        }
        return out;
    }

    /** 一行退款金额（按商品行退款金额归类目）。 */
    public record RefundLine(long categoryId, BigDecimal amount) {}

    /**
     * 退款：各行金额归各自类目，退款总额与行合计的差（退运费 − 面单费 − 赠品扣减等）归金额最大的行的类目；没有行时记类目 0。
     */
    public static Map<Long, BigDecimal> forRefund(List<RefundLine> lines, BigDecimal refundTotal) {
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        BigDecimal sum = BigDecimal.ZERO;
        long top = 0;
        BigDecimal topAmount = null;
        for (RefundLine l : lines) {
            BigDecimal a = z(l.amount());
            out.merge(l.categoryId(), a, BigDecimal::add);
            sum = sum.add(a);
            if (topAmount == null || a.compareTo(topAmount) > 0) {
                topAmount = a;
                top = l.categoryId();
            }
        }
        BigDecimal rest = z(refundTotal).subtract(sum);
        if (rest.signum() != 0 || out.isEmpty()) {
            out.merge(top, rest, BigDecimal::add);
        }
        return out;
    }

    private static BigDecimal z(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
