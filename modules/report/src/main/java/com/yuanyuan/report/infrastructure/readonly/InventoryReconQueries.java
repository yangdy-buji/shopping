package com.yuanyuan.report.infrastructure.readonly;

import com.yuanyuan.report.domain.InventoryReconRules.Key;
import com.yuanyuan.report.domain.InventoryReconRules.Quantities;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;

/**
 * 库存每日对账的跨模块只读取数（变更 iteration-4 #383）：inventory 的 stock / stock_log、trade 的 trade_order / order_item、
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
            Map<Key, BigDecimal> unshipped) {}

    private final ReadOnlyDb db;

    InventoryReconQueries(ReadOnlyDb db) {
        this.db = db;
    }

    public Facts load() {
        try (Connection c = db.dataSource().getConnection()) {
            boolean auto = c.getAutoCommit();
            int isolation = c.getTransactionIsolation();
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try {
                JdbcClient jdbc = JdbcClient.create(new SingleConnectionDataSource(c, true));
                return new Facts(stock(jdbc), ledger(jdbc), pending(jdbc), unshipped(jdbc));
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

    /** 未出库发货单（待打单、待商家发货、已打单、部分发货）的未发数量 = 数量 − 已发 − 已拦截。 */
    private static Map<Key, BigDecimal> unshipped(JdbcClient jdbc) {
        Map<Key, BigDecimal> out = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT di.offer_id, d.warehouse_id,
                        SUM(di.quantity - di.shipped_quantity - di.intercepted_quantity) AS q
                        FROM delivery_item di JOIN delivery_order d ON d.delivery_no = di.delivery_no
                        WHERE d.status IN ('PENDING_LABEL', 'PENDING_SELLER_SHIP', 'LABELED', 'PARTIALLY_SHIPPED')
                          AND di.item_type IN ('GOODS', 'GIFT')
                          AND di.offer_id IN (SELECT DISTINCT offer_id FROM stock)
                        GROUP BY di.offer_id, d.warehouse_id""").query(rs -> {
            out.put(new Key(rs.getLong("offer_id"), rs.getLong("warehouse_id")), rs.getBigDecimal("q"));
        });
        return out;
    }
}
