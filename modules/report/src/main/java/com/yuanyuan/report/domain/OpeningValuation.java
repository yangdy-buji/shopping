package com.yuanyuan.report.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 期初库存估值补记的判定（UAT E20，变更 iteration-5 #726）。切片 D2（库存账务）上线前的库存变动没有凭证，INVENTORY_ASSET 余额 ≠ Σ 在库 × 均价。
 * 补记金额完全由数据算出：在“账本开始记库存凭证”的时点（最早一张 INVENTORY / COGS 凭证）之前，
 * ① 带成本、且该业务单号（调整单号 / 包裹号 / 售后单号）没有任何 INVENTORY / COGS 凭证的流水，按流水单价计价（入库、盘点为正，出库为负）；
 * ② 不带成本、改变在库数量的流水（如 D2 前的退货回库），按当前移动加权成本计价。
 * 全新库在第一张凭证之前没有流水，结果为 0（空操作）。已补记过的金额（凭证 INVENTORY / OPENING-VALUATION）从结果中扣除，补记后剩余为 0。
 * 剩余金额须与当前账实差额（估值 − 账面）在对账容差内一致才可补记：不一致说明还有别的真实差异或在途，补记会把它们一起抹平。
 */
public final class OpeningValuation {

    private OpeningValuation() {}

    /**
     * 一组流水（offer × 仓 × 种类）。
     *
     * @param kind stock_log.biz_type；不带成本的追加后缀 _UNCOSTED
     * @param rows 流水条数
     * @param quantity 在库数量变动（available + locked + committed）
     * @param value 计价金额（带符号，未舍入）
     */
    public record Line(long offerId, long warehouseId, String kind, long rows, BigDecimal quantity, BigDecimal value) {}

    /**
     * @param computed Σ 各组金额（2 位，四舍五入）
     * @param remaining computed − 已补记
     * @param currentGap 当前估值 − 账面（2 位）
     * @param consistent |remaining − currentGap| ≤ 容差
     * @param applicable remaining ≠ 0 且 consistent
     * @param byKind 各种类合计（2 位）
     */
    public record Assessment(
            BigDecimal computed,
            BigDecimal alreadyPosted,
            BigDecimal remaining,
            BigDecimal currentGap,
            BigDecimal tolerance,
            boolean consistent,
            boolean applicable,
            Map<String, BigDecimal> byKind) {}

    public static Assessment assess(
            List<Line> lines, BigDecimal alreadyPosted, BigDecimal book, BigDecimal stockValue, BigDecimal tolerance) {
        BigDecimal sum = BigDecimal.ZERO;
        Map<String, BigDecimal> byKind = new TreeMap<>();
        for (Line l : lines) {
            BigDecimal v = z(l.value());
            sum = sum.add(v);
            byKind.merge(l.kind(), v, BigDecimal::add);
        }
        byKind.replaceAll((k, v) -> cents(v));
        BigDecimal computed = cents(sum);
        BigDecimal posted = cents(z(alreadyPosted));
        BigDecimal remaining = computed.subtract(posted);
        BigDecimal gap = cents(z(stockValue)).subtract(cents(z(book)));
        BigDecimal tol = z(tolerance);
        boolean consistent = remaining.subtract(gap).abs().compareTo(tol) <= 0;
        return new Assessment(
                computed,
                posted,
                remaining,
                gap,
                tol,
                consistent,
                remaining.signum() != 0 && consistent,
                Map.copyOf(byKind));
    }

    private static BigDecimal cents(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal z(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
