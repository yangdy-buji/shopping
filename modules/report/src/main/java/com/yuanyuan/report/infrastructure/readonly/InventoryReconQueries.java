package com.yuanyuan.report.infrastructure.readonly;

import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.report.domain.InventoryReconRules.Key;
import com.yuanyuan.report.domain.InventoryReconRules.Quantities;
import com.yuanyuan.report.domain.OpeningValuation;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;

/**
 * 库存每日对账的跨模块只读取数（变更 iteration-4 #383；账实核对切片 D2 #408 追加 inventory 的 offer_cost 与 settlement 的 ledger_posting）：
 * inventory 的 stock / stock_log、trade 的 trade_order / order_item、
 * fulfillment 的 delivery_order / delivery_item，登记在 db/readonly-exceptions.yml。四组查询在同一个 REPEATABLE READ 只读事务里执行
 * （InnoDB 一致性快照），避免下单、付款、出库在两次查询之间推进造成的假差异。只取数量，不含个人信息。
 */
@Component
public class InventoryReconQueries {

    /** 一个快照内取到的全部事实。 */
    public record Facts(
            Map<Key, Quantities> stock,
            Map<Key, Quantities> ledger,
            Map<Long, BigDecimal> pendingByOffer,
            Map<Key, BigDecimal> unshipped,
            Valuation valuation) {}

    /**
     * 账实核对的取数（切片 D2，变更 iteration-4 #408）：只算自营（seller_id = 1）。
     *
     * @param book INVENTORY_ASSET 余额（借 − 贷）
     * @param stockValue Σ (available + locked + committed) × offer_cost.avg_unit_cost（没有成本记录的 offer 计 0，残次零账面不计）
     * @param costLines stock_log.unit_cost 非空的流水条数（每条金额取 2 位的舍入）
     * @param recomputedUnits Σ_offer 均价重算次数（INBOUND / OPENING 调整与带成本的可售退货）× max(qty_basis, 当前在手)
     */
    public record Valuation(BigDecimal book, BigDecimal stockValue, long costLines, BigDecimal recomputedUnits) {}

    /** 自营卖家（一期平台是唯一卖家）。 */
    static final long SELF_SELLER_ID = 1L;

    private final ReadOnlyDb db;

    InventoryReconQueries(ReadOnlyDb db) {
        this.db = db;
    }

    public Facts load() {
        return inSnapshot(
                jdbc -> new Facts(stock(jdbc), ledger(jdbc), pending(jdbc), unshipped(jdbc), valuation(jdbc)));
    }

    /**
     * 期初库存估值补记的取数（UAT E20，变更 iteration-5 #726），与账实核对同一快照。
     *
     * @param ledgerStart 最早一张 INVENTORY / COGS 凭证的时间（不含补记凭证）；没有凭证为空，此时 lines 为空
     * @param lines 账本开始之前、没有凭证的带成本流水（按流水单价）与不带成本的在库变动（按当前均价），按 offer × 仓 × 种类汇总
     * @param alreadyPosted 已补记的 INVENTORY_ASSET 净额（凭证 INVENTORY / OPENING-VALUATION）
     */
    public record OpeningFacts(
            java.time.Instant ledgerStart,
            List<OpeningValuation.Line> lines,
            BigDecimal alreadyPosted,
            Valuation valuation) {}

    /** 补记凭证业务号（与结算 InventoryPostingRules.OPENING_VALUATION_BIZ_NO 一致；结算不对报表开放 api，这里按值引用）。 */
    static final String OPENING_BIZ_NO = "OPENING-VALUATION";

    public OpeningFacts openingFacts() {
        return inSnapshot(jdbc -> {
            java.time.LocalDateTime start =
                    jdbc.sql("""
                            SELECT MIN(occurred_at) FROM ledger_journal
                            WHERE biz_type IN ('INVENTORY', 'COGS') AND biz_no <> ?""").param(OPENING_BIZ_NO).query(java.time.LocalDateTime.class).list().stream()
                            .filter(java.util.Objects::nonNull)
                            .findFirst()
                            .orElse(null);
            List<OpeningValuation.Line> lines = new java.util.ArrayList<>();
            if (start != null) {
                jdbc.sql("""
                                SELECT l.offer_id, l.warehouse_id, l.biz_type, COUNT(*) AS n,
                                SUM(l.delta_available + l.delta_locked + l.delta_committed) AS q,
                                SUM((l.delta_available + l.delta_locked + l.delta_committed) * l.unit_cost) AS v
                                FROM stock_log l
                                WHERE l.seller_id = ? AND l.unit_cost IS NOT NULL AND l.created_at < ?
                                  AND l.delta_available + l.delta_locked + l.delta_committed <> 0
                                  AND NOT EXISTS (SELECT 1 FROM ledger_journal j WHERE j.biz_no = l.biz_no
                                                  AND j.biz_type IN ('INVENTORY', 'COGS'))
                                GROUP BY l.offer_id, l.warehouse_id, l.biz_type
                                ORDER BY l.offer_id, l.warehouse_id, l.biz_type""").params(SELF_SELLER_ID, start).query(rs -> {
                    lines.add(openingLine(rs, rs.getString("biz_type")));
                });
                jdbc.sql("""
                                SELECT l.offer_id, l.warehouse_id, l.biz_type, COUNT(*) AS n,
                                SUM(l.delta_available + l.delta_locked + l.delta_committed) AS q,
                                SUM((l.delta_available + l.delta_locked + l.delta_committed) * c.avg_unit_cost) AS v
                                FROM stock_log l JOIN offer_cost c ON c.offer_id = l.offer_id
                                WHERE l.seller_id = ? AND l.unit_cost IS NULL AND l.created_at < ?
                                  AND l.delta_available + l.delta_locked + l.delta_committed <> 0
                                GROUP BY l.offer_id, l.warehouse_id, l.biz_type
                                ORDER BY l.offer_id, l.warehouse_id, l.biz_type""").params(SELF_SELLER_ID, start).query(rs -> {
                    lines.add(openingLine(rs, rs.getString("biz_type") + "_UNCOSTED"));
                });
            }
            BigDecimal posted =
                    jdbc.sql("""
                            SELECT COALESCE(SUM(CASE p.direction WHEN 'D' THEN p.amount ELSE -p.amount END), 0)
                            FROM ledger_posting p JOIN ledger_journal j ON j.journal_no = p.journal_no
                            WHERE j.biz_type = 'INVENTORY' AND j.biz_no = ? AND p.account_code = 'INVENTORY_ASSET'""").param(OPENING_BIZ_NO).query(BigDecimal.class).single();
            return new OpeningFacts(
                    start == null ? null : start.toInstant(java.time.ZoneOffset.UTC), lines, posted, valuation(jdbc));
        });
    }

    private static OpeningValuation.Line openingLine(java.sql.ResultSet rs, String kind) throws SQLException {
        return new OpeningValuation.Line(
                rs.getLong("offer_id"),
                rs.getLong("warehouse_id"),
                kind,
                rs.getLong("n"),
                rs.getBigDecimal("q"),
                rs.getBigDecimal("v"));
    }

    /** 在一个 REPEATABLE READ 只读事务（InnoDB 一致性快照）里执行，结束时回滚并恢复连接设置。 */
    private <T> T inSnapshot(java.util.function.Function<JdbcClient, T> work) {
        try (Connection c = db.dataSource().getConnection()) {
            boolean auto = c.getAutoCommit();
            int isolation = c.getTransactionIsolation();
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try {
                JdbcClient jdbc = JdbcClient.create(new SingleConnectionDataSource(c, true));
                return work.apply(jdbc);
            } finally {
                c.rollback();
                c.setAutoCommit(auto);
                c.setTransactionIsolation(isolation);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("inventory reconciliation query failed", e);
        }
    }

    private static Map<Key, Quantities> stock(JdbcClient jdbc) {
        Map<Key, Quantities> out = new LinkedHashMap<>();
        jdbc.sql("SELECT offer_id, warehouse_id, available, locked, committed, defective FROM stock")
                .query(rs -> {
                    out.put(
                            new Key(rs.getLong("offer_id"), rs.getLong("warehouse_id")),
                            new Quantities(
                                    rs.getBigDecimal("available"),
                                    rs.getBigDecimal("locked"),
                                    rs.getBigDecimal("committed"),
                                    rs.getBigDecimal("defective")));
                });
        return out;
    }

    private static Map<Key, Quantities> ledger(JdbcClient jdbc) {
        Map<Key, Quantities> out = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT offer_id, warehouse_id, SUM(delta_available) AS a, SUM(delta_locked) AS l,
                        SUM(delta_committed) AS c, SUM(delta_defective) AS d
                        FROM stock_log GROUP BY offer_id, warehouse_id""").query(rs -> {
            out.put(
                    new Key(rs.getLong("offer_id"), rs.getLong("warehouse_id")),
                    new Quantities(
                            rs.getBigDecimal("a"),
                            rs.getBigDecimal("l"),
                            rs.getBigDecimal("c"),
                            rs.getBigDecimal("d")));
        });
        return out;
    }

    private static Valuation valuation(JdbcClient jdbc) {
        BigDecimal book = jdbc.sql("""
                        SELECT COALESCE(SUM(CASE direction WHEN 'D' THEN amount ELSE -amount END), 0)
                        FROM ledger_posting WHERE account_code = 'INVENTORY_ASSET'""").query(BigDecimal.class).single();
        BigDecimal stockValue =
                jdbc.sql("""
                        SELECT COALESCE(SUM((s.available + s.locked + s.committed) * c.avg_unit_cost), 0)
                        FROM stock s JOIN offer_cost c ON c.offer_id = s.offer_id
                        WHERE s.seller_id = ?""").param(SELF_SELLER_ID).query(BigDecimal.class).single();
        Long costLines = jdbc.sql("SELECT COUNT(*) FROM stock_log WHERE seller_id = ? AND unit_cost IS NOT NULL")
                .param(SELF_SELLER_ID)
                .query(Long.class)
                .single();
        BigDecimal recomputed =
                jdbc.sql("""
                        SELECT COALESCE(SUM(r.n * GREATEST(c.qty_basis, COALESCE(h.on_hand, 0))), 0)
                        FROM (SELECT offer_id, COUNT(*) AS n FROM stock_log
                              WHERE seller_id = ? AND unit_cost IS NOT NULL
                                AND ((biz_type = 'ADJUST' AND (reason LIKE 'INBOUND%' OR reason LIKE 'OPENING%'))
                                     OR biz_type = 'RESTORE')
                              GROUP BY offer_id) r
                        JOIN offer_cost c ON c.offer_id = r.offer_id
                        LEFT JOIN (SELECT offer_id, SUM(available + locked + committed) AS on_hand FROM stock
                                   GROUP BY offer_id) h ON h.offer_id = r.offer_id""").param(SELF_SELLER_ID).query(BigDecimal.class).single();
        return new Valuation(book, stockValue, costLines == null ? 0 : costLines, recomputed);
    }

    /** 待支付子单的商品与赠品行（服务行不占库存；只算有库存行的 offer，券码等虚拟商品没有库存行）。 */
    private static Map<Long, BigDecimal> pending(JdbcClient jdbc) {
        Map<Long, BigDecimal> out = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT i.offer_id, SUM(i.quantity) AS q
                        FROM order_item i JOIN trade_order o ON o.order_no = i.order_no
                        WHERE o.status = 'WAIT_PAY' AND i.item_type IN ('GOODS', 'GIFT')
                          AND i.offer_id IN (SELECT DISTINCT offer_id FROM stock)
                        GROUP BY i.offer_id""").query(rs -> {
            out.put(rs.getLong("offer_id"), rs.getBigDecimal("q"));
        });
        return out;
    }

    /**
     * 未出库发货单状态：引用履约 api 的 {@link DeliveryStatus#AWAITING_OUTBOUND}（待打单、待商家发货、送装待服务方提货、已打单、部分发货），
     * 不在本模块另写一份（UAT E18：原列表漏了 PENDING_PROVIDER_PICKUP，变更 iteration-5 #722）。
     */
    static final List<String> UNSHIPPED_STATUSES =
            DeliveryStatus.awaitingOutboundNames().stream().sorted().toList();

    static final String UNSHIPPED_SQL = """
            SELECT di.offer_id, d.warehouse_id,
            SUM(di.quantity - di.shipped_quantity - di.intercepted_quantity) AS q
            FROM delivery_item di JOIN delivery_order d ON d.delivery_no = di.delivery_no
            WHERE d.status IN (:statuses)
              AND di.item_type IN ('GOODS', 'GIFT')
              AND di.offer_id IN (SELECT DISTINCT offer_id FROM stock)
            GROUP BY di.offer_id, d.warehouse_id""";

    /** 未出库发货单的未发数量 = 数量 − 已发 − 已拦截。 */
    private static Map<Key, BigDecimal> unshipped(JdbcClient jdbc) {
        Map<Key, BigDecimal> out = new LinkedHashMap<>();
        jdbc.sql(UNSHIPPED_SQL).param("statuses", UNSHIPPED_STATUSES).query(rs -> {
            out.put(new Key(rs.getLong("offer_id"), rs.getLong("warehouse_id")), rs.getBigDecimal("q"));
        });
        return out;
    }
}
