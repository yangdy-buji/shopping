package com.yuanyuan.report.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 库存每日对账规则（库存与仓储“对账”；变更 iteration-4 #383）。纯函数：输入同一快照内的库存行、流水累加、待支付订单与未出库发货单，
 * 输出差异。数量一律按 compareTo 比较（DECIMAL(18,3) 标度不同不算差异）。
 */
public final class InventoryReconRules {

    private InventoryReconRules() {}

    public enum CheckType {
        LEDGER,
        LOCKED,
        COMMITTED
    }

    /** offer × 仓 的键；LOCKED 的 warehouseId 为 0。 */
    public record Key(long offerId, long warehouseId) implements Comparable<Key> {
        @Override
        public int compareTo(Key o) {
            int c = Long.compare(offerId, o.offerId);
            return c != 0 ? c : Long.compare(warehouseId, o.warehouseId);
        }
    }

    /** 四个数量（库存当前值或流水累加）。 */
    public record Quantities(BigDecimal available, BigDecimal locked, BigDecimal committed, BigDecimal defective) {
        public static final Quantities ZERO =
                new Quantities(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    /** 一条差异。detail 只用于 LEDGER（不一致的列名）。 */
    public record Diff(CheckType type, Key key, BigDecimal expected, BigDecimal actual, String detail) {}

    /**
     * @param stock 库存当前值（offer × 仓）
     * @param ledger 流水累加（offer × 仓；没有流水的行视为 0）
     * @param pendingByOffer 待支付子单商品与赠品行数量（只含有库存行的 offer）
     * @param unshipped 未出库发货单未发数量（offer × 仓，只含有库存行的 offer）
     */
    public static List<Diff> compare(
            Map<Key, Quantities> stock,
            Map<Key, Quantities> ledger,
            Map<Long, BigDecimal> pendingByOffer,
            Map<Key, BigDecimal> unshipped) {
        List<Diff> out = new ArrayList<>();
        // LEDGER：流水累加 = 当前值（流水有、库存行没有也算差异）
        Set<Key> keys = new TreeSet<>(stock.keySet());
        keys.addAll(ledger.keySet());
        for (Key k : keys) {
            Quantities now = stock.getOrDefault(k, Quantities.ZERO);
            Quantities sum = ledger.getOrDefault(k, Quantities.ZERO);
            List<String> cols = new ArrayList<>();
            BigDecimal expected = BigDecimal.ZERO;
            BigDecimal actual = BigDecimal.ZERO;
            if (ne(now.available(), sum.available())) {
                cols.add("available");
                expected = expected.add(z(sum.available()));
                actual = actual.add(z(now.available()));
            }
            if (ne(now.locked(), sum.locked())) {
                cols.add("locked");
                expected = expected.add(z(sum.locked()));
                actual = actual.add(z(now.locked()));
            }
            if (ne(now.committed(), sum.committed())) {
                cols.add("committed");
                expected = expected.add(z(sum.committed()));
                actual = actual.add(z(now.committed()));
            }
            if (ne(now.defective(), sum.defective())) {
                cols.add("defective");
                expected = expected.add(z(sum.defective()));
                actual = actual.add(z(now.defective()));
            }
            if (!cols.isEmpty()) {
                out.add(new Diff(CheckType.LEDGER, k, expected, actual, String.join(",", cols)));
            }
        }
        // LOCKED：按 offer 汇总
        Map<Long, BigDecimal> lockedByOffer = new TreeMap<>();
        stock.forEach((k, q) -> lockedByOffer.merge(k.offerId(), z(q.locked()), BigDecimal::add));
        Set<Long> offers = new TreeSet<>(lockedByOffer.keySet());
        offers.addAll(pendingByOffer.keySet());
        for (Long offer : offers) {
            BigDecimal expected = z(pendingByOffer.get(offer));
            BigDecimal actual = z(lockedByOffer.get(offer));
            if (expected.compareTo(actual) != 0) {
                out.add(new Diff(CheckType.LOCKED, new Key(offer, 0), expected, actual, ""));
            }
        }
        // COMMITTED：offer × 仓
        Set<Key> ck = new TreeSet<>(stock.keySet());
        ck.addAll(unshipped.keySet());
        for (Key k : ck) {
            BigDecimal expected = z(unshipped.get(k));
            BigDecimal actual = z(stock.getOrDefault(k, Quantities.ZERO).committed());
            if (expected.compareTo(actual) != 0) {
                out.add(new Diff(CheckType.COMMITTED, k, expected, actual, ""));
            }
        }
        return out;
    }

    /** LEDGER 差异当日确认；LOCKED / COMMITTED 前一业务日出现过同一键才确认（排除在途窗口）。 */
    public static boolean confirmed(Diff d, Set<String> previousDayKeys) {
        return d.type() == CheckType.LEDGER
                || previousDayKeys.contains(keyOf(d.type().name(), d.key()));
    }

    public static String keyOf(String type, Key k) {
        return type + ":" + k.offerId() + ":" + k.warehouseId();
    }

    private static boolean ne(BigDecimal a, BigDecimal b) {
        return z(a).compareTo(z(b)) != 0;
    }

    private static BigDecimal z(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
