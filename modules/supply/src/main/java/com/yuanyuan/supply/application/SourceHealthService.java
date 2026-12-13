package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.supply.api.SourceHealthApi;
import com.yuanyuan.supply.api.SupplyError;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * 货源健康的只读统计（平台 SPI 计划 X4；设计变更 platform-spi #661）。只读本模块的表（绑定、按仓库存、采购单与行、索赔、成本历史），不调接入包。
 * 已受理 = 状态 ACCEPTED / IN_FULFILLMENT / SHIPPED / DELIVERED；缺货 = 状态 REJECTED 且 reject_code = OUT_OF_STOCK。
 */
@Service
class SourceHealthService implements SourceHealthApi {

    private static final String ACCEPTED = "'ACCEPTED', 'IN_FULFILLMENT', 'SHIPPED', 'DELIVERED'";

    private final JdbcClient jdbc;

    SourceHealthService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 按 offer 汇总区间 [from, to) 的货源健康度：offer 超 MAX_IDS（200）、区间为空或超 MAX_DAYS（92 天）抛 SUP_INVALID_ARGUMENT。
     * 可用库存 = 启用绑定的货源库存按 pack_qty 向下取整求和；采购单数只计已受理状态，缺货数计 REJECTED 且 reject_code = OUT_OF_STOCK，另计关联索赔数。
     * 采购实付 = 行成本 + 实付总额高出行成本的部分按比例分摊；成本变动取首选绑定（启用优先、按 priority）区间内首末成本的变动比例。
     * 没有任何绑定的 offer 不出现在结果里；只读，不写库。
     */
    @Override
    public Map<Long, OfferSourceHealth> byOffer(Collection<Long> offerIds, Instant from, Instant to) {
        List<Long> ids = check(offerIds, from, to);
        if (ids.isEmpty()) {
            return Map.of();
        }
        LocalDateTime f = utc(from);
        LocalDateTime t = utc(to);
        Map<Long, Stock> stock = stockByOffer(ids);
        Map<Long, Po> po = poCountsByOffer(ids, f, t);
        Map<Long, Paid> paid = paidByOffer(ids, f, t);
        Map<Long, BigDecimal> cost = costChangeByOffer(ids, f, t);
        return assemble(ids, stock, po, paid, cost);
    }

    private record Stock(long available, boolean known) {}

    private record Po(long orders, long stockouts, long claims) {}

    private record Paid(BigDecimal amount, long units, String currency) {}

    /** 可用库存：启用绑定的货源库存按 pack_qty 向下取整求和，另记是否有过库存数据。 */
    private Map<Long, Stock> stockByOffer(List<Long> ids) {
        Map<Long, Stock> stock = new HashMap<>();
        jdbc.sql("""
                        SELECT b.offer_id,
                               COALESCE(SUM(CASE WHEN b.active = 1 THEN FLOOR(COALESCE(s.total, 0) / b.pack_qty) END), 0) AS available,
                               MAX(CASE WHEN s.total IS NOT NULL THEN 1 ELSE 0 END) AS known
                          FROM supply_sku_binding b
                          LEFT JOIN (SELECT source_variant_id, SUM(available) AS total FROM supply_source_stock
                                      GROUP BY source_variant_id) s ON s.source_variant_id = b.source_variant_id
                         WHERE b.offer_id IN (:ids)
                         GROUP BY b.offer_id""")
                .param("ids", ids)
                .query((rs, n) ->
                        Map.entry(rs.getLong("offer_id"), new Stock(rs.getLong("available"), rs.getInt("known") == 1)))
                .list()
                .forEach(e -> stock.put(e.getKey(), e.getValue()));
        return stock;
    }

    /** 区间内的采购单数（已受理）、缺货拒单数与关联索赔数。 */
    private Map<Long, Po> poCountsByOffer(List<Long> ids, LocalDateTime f, LocalDateTime t) {
        Map<Long, Po> po = new HashMap<>();
        jdbc.sql("""
                        SELECT l.offer_id,
                               COUNT(DISTINCT CASE WHEN p.status IN (%s) THEN p.id END) AS orders,
                               COUNT(DISTINCT CASE WHEN p.status = 'REJECTED' AND p.reject_code = 'OUT_OF_STOCK' THEN p.id END) AS stockouts,
                               (SELECT COUNT(*) FROM supply_claim c
                                 WHERE c.created_at >= :from AND c.created_at < :to
                                   AND c.po_id IN (SELECT l2.po_id FROM supply_purchase_order_line l2 WHERE l2.offer_id = l.offer_id))
                                 AS claims
                          FROM supply_purchase_order_line l
                          JOIN supply_purchase_order p ON p.id = l.po_id
                         WHERE l.offer_id IN (:ids) AND p.created_at >= :from AND p.created_at < :to
                         GROUP BY l.offer_id""".formatted(ACCEPTED))
                .param("ids", ids)
                .param("from", f)
                .param("to", t)
                .query((rs, n) -> Map.entry(
                        rs.getLong("offer_id"),
                        new Po(rs.getLong("orders"), rs.getLong("stockouts"), rs.getLong("claims"))))
                .list()
                .forEach(e -> po.put(e.getKey(), e.getValue()));
        return po;
    }

    /** 区间内已受理采购单的采购实付、件数与币种。 */
    private Map<Long, Paid> paidByOffer(List<Long> ids, LocalDateTime f, LocalDateTime t) {
        // 采购实付：该 offer 的行成本 + 采购单实付总额高出行成本合计部分按行成本比例分摊（CJ 的应付含运费，#368）
        Map<Long, Paid> paid = new HashMap<>();
        jdbc.sql("""
                        SELECT x.offer_id,
                               SUM(x.line_cost + CASE WHEN x.actual_total IS NOT NULL AND x.po_cost > 0 AND x.actual_total > x.po_cost
                                                      THEN (x.actual_total - x.po_cost) * x.line_cost / x.po_cost ELSE 0 END) AS paid,
                               SUM(x.units) AS units,
                               MAX(x.currency) AS currency
                          FROM (SELECT l.offer_id, p.id, p.actual_total, p.currency,
                                       SUM(COALESCE(l.actual_unit_cost, l.expected_unit_cost) * l.qty) AS line_cost,
                                       SUM(l.order_qty) AS units,
                                       (SELECT SUM(COALESCE(a.actual_unit_cost, a.expected_unit_cost) * a.qty)
                                          FROM supply_purchase_order_line a WHERE a.po_id = p.id) AS po_cost
                                  FROM supply_purchase_order_line l
                                  JOIN supply_purchase_order p ON p.id = l.po_id
                                 WHERE l.offer_id IN (:ids) AND p.created_at >= :from AND p.created_at < :to
                                   AND p.status IN (%s)
                                 GROUP BY l.offer_id, p.id, p.actual_total, p.currency) x
                         GROUP BY x.offer_id""".formatted(ACCEPTED))
                .param("ids", ids)
                .param("from", f)
                .param("to", t)
                .query((rs, n) -> Map.entry(
                        rs.getLong("offer_id"),
                        new Paid(rs.getBigDecimal("paid"), rs.getLong("units"), rs.getString("currency"))))
                .list()
                .forEach(e -> paid.put(e.getKey(), e.getValue()));
        return paid;
    }

    /** 首选绑定（启用优先、按 priority）区间内首末成本的变动比例；算不出的 offer 不放进结果。 */
    private Map<Long, BigDecimal> costChangeByOffer(List<Long> ids, LocalDateTime f, LocalDateTime t) {
        Map<Long, BigDecimal> cost = new HashMap<>();
        jdbc.sql("""
                        SELECT b.offer_id,
                               (SELECT h.old_amount FROM supply_cost_history h
                                 WHERE h.source_variant_id = b.source_variant_id AND h.observed_at >= :from AND h.observed_at < :to
                                 ORDER BY h.observed_at, h.id LIMIT 1) AS first_old,
                               (SELECT h.new_amount FROM supply_cost_history h
                                 WHERE h.source_variant_id = b.source_variant_id AND h.observed_at >= :from AND h.observed_at < :to
                                 ORDER BY h.observed_at DESC, h.id DESC LIMIT 1) AS last_new
                          FROM supply_sku_binding b
                         WHERE b.offer_id IN (:ids)
                           AND b.id = (SELECT b2.id FROM supply_sku_binding b2 WHERE b2.offer_id = b.offer_id
                                        ORDER BY b2.active DESC, b2.priority, b2.id LIMIT 1)""")
                .param("ids", ids)
                .param("from", f)
                .param("to", t)
                .query((rs, n) -> {
                    BigDecimal first = rs.getBigDecimal("first_old");
                    BigDecimal last = rs.getBigDecimal("last_new");
                    BigDecimal ratio = first == null || last == null || first.signum() == 0
                            ? null
                            : last.subtract(first).divide(first, 4, RoundingMode.HALF_UP);
                    return new Object[] {rs.getLong("offer_id"), ratio};
                })
                .list()
                .forEach(r -> {
                    if (r[1] != null) {
                        cost.put((Long) r[0], (BigDecimal) r[1]);
                    }
                });
        return cost;
    }

    /** 按入参顺序组装结果：没有绑定（无库存行）的 offer 跳过，采购实付保留两位小数，币种缺省取站点币种。 */
    private static Map<Long, OfferSourceHealth> assemble(
            List<Long> ids,
            Map<Long, Stock> stock,
            Map<Long, Po> po,
            Map<Long, Paid> paid,
            Map<Long, BigDecimal> cost) {
        Map<Long, OfferSourceHealth> out = new LinkedHashMap<>();
        for (Long id : ids) {
            Stock s = stock.get(id);
            if (s == null) {
                continue;
            }
            Po p = po.getOrDefault(id, new Po(0, 0, 0));
            Paid m = paid.get(id);
            Currency cur =
                    Currency.getInstance(m == null || m.currency() == null ? SiteContext.currencyCode() : m.currency());
            BigDecimal amount = m == null || m.amount() == null
                    ? BigDecimal.ZERO
                    : m.amount().setScale(2, RoundingMode.HALF_UP);
            out.put(
                    id,
                    new OfferSourceHealth(
                            s.available(),
                            s.known(),
                            p.orders(),
                            p.stockouts(),
                            p.claims(),
                            Money.of(amount, cur),
                            m == null ? 0 : m.units(),
                            cost.get(id)));
        }
        return out;
    }

    @Override
    public Map<Long, SupplierHistory> bySupplier(Collection<Long> supplierIds, Instant from, Instant to) {
        List<Long> ids = check(supplierIds, from, to);
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, SupplierHistory> out = new LinkedHashMap<>();
        ids.forEach(id -> out.put(id, new SupplierHistory(0, 0, 0)));
        jdbc.sql("""
                        SELECT p.supplier_id,
                               COUNT(*) AS orders,
                               SUM(CASE WHEN p.status = 'REJECTED' AND p.reject_code = 'OUT_OF_STOCK' THEN 1 ELSE 0 END) AS stockouts,
                               (SELECT COUNT(*) FROM supply_claim c WHERE c.supplier_id = p.supplier_id
                                   AND c.created_at >= :from AND c.created_at < :to) AS claims
                          FROM supply_purchase_order p
                         WHERE p.supplier_id IN (:ids) AND p.created_at >= :from AND p.created_at < :to
                           AND p.submitted_at IS NOT NULL
                         GROUP BY p.supplier_id""")
                .param("ids", ids)
                .param("from", utc(from))
                .param("to", utc(to))
                .query((rs, n) -> Map.entry(
                        rs.getLong("supplier_id"),
                        new SupplierHistory(rs.getLong("orders"), rs.getLong("stockouts"), rs.getLong("claims"))))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        // 区间内没有采购单、但有索赔的供应商
        jdbc.sql("""
                        SELECT supplier_id, COUNT(*) AS claims FROM supply_claim
                         WHERE supplier_id IN (:ids) AND created_at >= :from AND created_at < :to
                         GROUP BY supplier_id""")
                .param("ids", ids)
                .param("from", utc(from))
                .param("to", utc(to))
                .query((rs, n) -> Map.entry(rs.getLong("supplier_id"), rs.getLong("claims")))
                .list()
                .forEach(e -> {
                    SupplierHistory h = out.get(e.getKey());
                    if (h.purchaseOrders() == 0) {
                        out.put(e.getKey(), new SupplierHistory(0, 0, e.getValue()));
                    }
                });
        return out;
    }

    private static List<Long> check(Collection<Long> ids, Instant from, Instant to) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        if (ids.size() > MAX_IDS
                || from == null
                || to == null
                || !from.isBefore(to)
                || Duration.between(from, to).compareTo(Duration.ofDays(MAX_DAYS)) > 0) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return ids.stream().distinct().toList();
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
