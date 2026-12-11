package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.utc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 供应商订单（supply_supplier_order）：一张采购单可对应多张，换单时旧行置 REPLACED。 */
@Repository
public class SupplierOrderRepository {

    private final JdbcClient jdbc;

    public SupplierOrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record SupplierOrderRow(
            long id, long poId, String extOrderId, String rawStatus, String status, BigDecimal payable) {}

    /** 新增或更新状态；返回行 id。 */
    public long upsertSupplierOrder(
            long id,
            long supplierId,
            long poId,
            String extOrderId,
            String rawStatus,
            String status,
            BigDecimal payable,
            String currency,
            Instant paidAt,
            String payTxnId,
            Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_supplier_order (id, supplier_id, po_id, ext_order_id, raw_status, status, payable,
                          currency, paid_at, pay_txn_id, version, created_at, updated_at)
                        VALUES (:id, :sup, :po, :ext, :raw, :status, :payable, :cur, :paid, :txn, 0, :now, :now)
                        ON DUPLICATE KEY UPDATE raw_status = COALESCE(VALUES(raw_status), raw_status),
                          status = VALUES(status), payable = COALESCE(VALUES(payable), payable),
                          paid_at = COALESCE(paid_at, VALUES(paid_at)), pay_txn_id = COALESCE(pay_txn_id, VALUES(pay_txn_id)),
                          version = version + 1, updated_at = VALUES(updated_at)""")
                .param("id", id)
                .param("sup", supplierId)
                .param("po", poId)
                .param("ext", extOrderId)
                .param("raw", rawStatus)
                .param("status", status)
                .param("payable", payable)
                .param("cur", currency)
                .param("paid", utc(paidAt))
                .param("txn", payTxnId)
                .param("now", utc(now))
                .update();
        return jdbc.sql("SELECT id FROM supply_supplier_order WHERE po_id = ? AND ext_order_id = ?")
                .params(poId, extOrderId)
                .query(Long.class)
                .single();
    }

    /**
     * 供应商订单 id 变了或原单被拆走（S5-1，platform-spi #362）：旧行置 {@code REPLACED}（不再是活订单），新行继承旧行的应付与付款信息；
     * 采购单的主供应商订单 id 还是旧 id 时改指新 id（对账按它查；不动 version，免得打断提交循环的条件写回）。
     *
     * @return 是否替换了旧行（旧行不存在、已替换或与新 id 相同时为 false）
     */
    public boolean replaceSupplierOrder(long poId, String oldExtOrderId, String newExtOrderId, Instant now) {
        if (oldExtOrderId == null || oldExtOrderId.isBlank() || oldExtOrderId.equals(newExtOrderId)) {
            return false;
        }
        int replaced = jdbc.sql("UPDATE supply_supplier_order SET status = 'REPLACED', version = version + 1,"
                        + " updated_at = ? WHERE po_id = ? AND ext_order_id = ? AND status <> 'REPLACED'")
                .params(utc(now), poId, oldExtOrderId)
                .update();
        if (replaced == 0) {
            return false;
        }
        jdbc.sql("""
                        UPDATE supply_supplier_order n
                          JOIN supply_supplier_order o ON o.po_id = n.po_id AND o.ext_order_id = :old
                        SET n.payable = COALESCE(n.payable, o.payable), n.paid_at = COALESCE(n.paid_at, o.paid_at),
                          n.pay_txn_id = COALESCE(n.pay_txn_id, o.pay_txn_id), n.version = n.version + 1, n.updated_at = :now
                        WHERE n.po_id = :po AND n.ext_order_id = :neu""")
                .param("old", oldExtOrderId)
                .param("now", utc(now))
                .param("po", poId)
                .param("neu", newExtOrderId)
                .update();
        jdbc.sql("UPDATE supply_purchase_order SET ext_order_id = ?, updated_at = ? WHERE id = ? AND ext_order_id = ?")
                .params(newExtOrderId, utc(now), poId, oldExtOrderId)
                .update();
        return true;
    }

    public List<SupplierOrderRow> supplierOrders(long poId) {
        return jdbc.sql("SELECT id, po_id, ext_order_id, raw_status, status, payable FROM supply_supplier_order"
                        + " WHERE po_id = ? ORDER BY id")
                .param(poId)
                .query((rs, i) -> new SupplierOrderRow(
                        rs.getLong("id"),
                        rs.getLong("po_id"),
                        rs.getString("ext_order_id"),
                        rs.getString("raw_status"),
                        rs.getString("status"),
                        rs.getBigDecimal("payable")))
                .list();
    }
}
