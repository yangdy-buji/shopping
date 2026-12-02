package com.yuanyuan.report.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.report.api.TaxNexusApi.TaxNexusRow;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** 经济关联判定（纯函数，变更 iteration-5 #254）：销售额或笔数任一达到阈值即 EXCEEDED，任一达到提醒比例即 NEAR（偏保守，不区分“且 / 或”州）。 */
public final class TaxNexus {

    private TaxNexus() {}

    /** @param orders null = 该州没有笔数标准 */
    public record Threshold(BigDecimal sales, Integer orders) {}

    /** 州累计（州代码大写）。 */
    public record StateTotal(String state, BigDecimal sales, int orders) {}

    public record Thresholds(
            BigDecimal defaultSales, Integer defaultOrders, BigDecimal nearRatio, Map<String, Threshold> states) {
        Threshold of(String state) {
            Threshold t = states.get(state);
            if (t == null) {
                return new Threshold(defaultSales, defaultOrders);
            }
            // 州覆盖只写了销售额：该州没有笔数标准（如 CA、TX），不继承默认笔数
            return new Threshold(t.sales() == null ? defaultSales : t.sales(), t.orders());
        }
    }

    public static List<TaxNexusRow> evaluate(
            List<StateTotal> totals, Thresholds thresholds, Map<String, LocalDate> registered, LocalDate today) {
        List<TaxNexusRow> rows = new ArrayList<>();
        for (StateTotal t : totals) {
            Threshold th = thresholds.of(t.state());
            BigDecimal ratio = ratio(t.sales(), th.sales());
            if (th.orders() != null && th.orders() > 0) {
                ratio = ratio.max(ratio(BigDecimal.valueOf(t.orders()), BigDecimal.valueOf(th.orders())));
            }
            String status = ratio.compareTo(BigDecimal.ONE) >= 0
                    ? "EXCEEDED"
                    : ratio.compareTo(thresholds.nearRatio()) >= 0 ? "NEAR" : "OK";
            LocalDate from = registered.get(t.state());
            rows.add(new TaxNexusRow(
                    t.state(),
                    Money.of(t.sales().toPlainString(), SiteContext.currency()),
                    t.orders(),
                    Money.of(th.sales().toPlainString(), SiteContext.currency()),
                    th.orders(),
                    ratio.setScale(3, RoundingMode.HALF_UP),
                    status,
                    from != null && !from.isAfter(today),
                    from));
        }
        rows.sort(Comparator.comparing(TaxNexusRow::ratio).reversed().thenComparing(TaxNexusRow::state));
        return rows;
    }

    private static BigDecimal ratio(BigDecimal value, BigDecimal threshold) {
        if (threshold == null || threshold.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return value.divide(threshold, MathContext.DECIMAL64);
    }
}
