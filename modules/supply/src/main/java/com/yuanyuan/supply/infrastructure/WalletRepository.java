package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.nullableLong;
import static com.yuanyuan.supply.infrastructure.Db.utc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 供应商资金（平台 SPI S9）：余额流水 supply_wallet_txn（(connection_id, ext_txn_id) 唯一）、余额快照 supply_wallet_snapshot、对账差异
 * supply_recon_diff，以及对账要读的采购单实付（同模块表）。
 */
@Repository
public class WalletRepository {

    private final JdbcClient jdbc;

    public WalletRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 流水

    public record TxnRow(
            long id,
            long supplierId,
            String connectionId,
            String extTxnId,
            String type,
            BigDecimal amount,
            String currency,
            BigDecimal balanceAfter,
            Instant eventTime,
            String refOrder,
            String refClaim) {}

    private static TxnRow txn(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new TxnRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getString("connection_id"),
                rs.getString("ext_txn_id"),
                rs.getString("type"),
                rs.getBigDecimal("amount"),
                rs.getString("currency"),
                rs.getBigDecimal("balance_after"),
                instant(rs, "event_time"),
                rs.getString("ref_order"),
                rs.getString("ref_claim"));
    }

    public Optional<TxnRow> findTxn(String connectionId, String extTxnId) {
        return jdbc.sql("SELECT * FROM supply_wallet_txn WHERE connection_id = ? AND ext_txn_id = ?")
                .params(connectionId, extTxnId)
                .query(WalletRepository::txn)
                .optional();
    }

    public void insertTxn(TxnRow t, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_wallet_txn (id, supplier_id, connection_id, ext_txn_id, type, amount, currency, balance_after,
                          event_time, ref_order, ref_claim, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(
                        t.id(),
                        t.supplierId(),
                        t.connectionId(),
                        t.extTxnId(),
                        t.type(),
                        t.amount(),
                        t.currency(),
                        t.balanceAfter(),
                        utc(t.eventTime()),
                        t.refOrder(),
                        t.refClaim(),
                        utc(now),
                        utc(now))
                .update();
    }

    /** 同一流水后到的覆盖：只在事件时间不早于库里的时更新。 */
    public int updateTxn(TxnRow t, Instant now) {
        return jdbc.sql("""
                        UPDATE supply_wallet_txn SET type = ?, amount = ?, balance_after = ?, event_time = ?, ref_order = ?, ref_claim = ?,
                          updated_at = ?
                        WHERE connection_id = ? AND ext_txn_id = ? AND event_time <= ?""")
                .params(
                        t.type(),
                        t.amount(),
                        t.balanceAfter(),
                        utc(t.eventTime()),
                        t.refOrder(),
                        t.refClaim(),
                        utc(now),
                        t.connectionId(),
                        t.extTxnId(),
                        utc(t.eventTime()))
                .update();
    }

    public List<TxnRow> txns(String connectionId, Instant from, Instant to) {
        return jdbc.sql("SELECT * FROM supply_wallet_txn WHERE connection_id = ? AND event_time >= ? AND event_time < ?"
                        + " ORDER BY event_time, id")
                .params(connectionId, utc(from), utc(to))
                .query(WalletRepository::txn)
                .list();
    }

    public long countTxns(String connectionId) {
        return jdbc.sql("SELECT COUNT(*) FROM supply_wallet_txn WHERE connection_id = ?")
                .param(connectionId)
                .query(Long.class)
                .single();
    }

    /** [from, to) 内采购扣款绝对值合计。 */
    public BigDecimal paymentsBetween(String connectionId, Instant from, Instant to) {
        BigDecimal v = jdbc.sql("SELECT COALESCE(SUM(-amount), 0) FROM supply_wallet_txn WHERE connection_id = ?"
                        + " AND type = 'ORDER_PAYMENT' AND event_time >= ? AND event_time < ?")
                .params(connectionId, utc(from), utc(to))
                .query(BigDecimal.class)
                .single();
        return v == null ? BigDecimal.ZERO : v;
    }

    public Optional<Instant> lastPaymentAt(String connectionId) {
        return jdbc.sql(
                        "SELECT MAX(event_time) AS t FROM supply_wallet_txn WHERE connection_id = ? AND type = 'ORDER_PAYMENT'")
                .param(connectionId)
                .query((rs, i) -> Optional.ofNullable(instant(rs, "t")))
                .single();
    }

    // ---------------------------------------------------------------- 快照

    public record SnapshotRow(
            String connectionId, BigDecimal available, BigDecimal frozen, String currency, Instant observedAt) {}

    public void insertSnapshot(
            long id,
            long supplierId,
            String connectionId,
            BigDecimal available,
            BigDecimal frozen,
            String currency,
            String source,
            Instant observedAt,
            Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_wallet_snapshot (id, supplier_id, connection_id, available, frozen, currency, source, observed_at,
                          created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(id, supplierId, connectionId, available, frozen, currency, source, utc(observedAt), utc(now))
                .update();
    }

    public Optional<SnapshotRow> latestSnapshot(String connectionId) {
        return jdbc.sql("SELECT connection_id, available, frozen, currency, observed_at FROM supply_wallet_snapshot"
                        + " WHERE connection_id = ? ORDER BY observed_at DESC, id DESC LIMIT 1")
                .param(connectionId)
                .query((rs, i) -> new SnapshotRow(
                        rs.getString("connection_id"),
                        rs.getBigDecimal("available"),
                        rs.getBigDecimal("frozen"),
                        rs.getString("currency"),
                        instant(rs, "observed_at")))
                .optional();
    }

    // ---------------------------------------------------------------- 对账用的采购单

    public record PoRef(String poNo, String extOrderId, BigDecimal actualTotal, String currency) {}

    /** 该连接在 [from, to) 受理的采购单（有实付）。 */
    public List<PoRef> acceptedPos(String connectionId, Instant from, Instant to) {
        return jdbc.sql(
                        "SELECT po_no, ext_order_id, actual_total, currency FROM supply_purchase_order WHERE connection_id = ?"
                                + " AND accepted_at >= ? AND accepted_at < ? AND actual_total IS NOT NULL ORDER BY accepted_at")
                .params(connectionId, utc(from), utc(to))
                .query((rs, i) -> new PoRef(
                        rs.getString("po_no"),
                        rs.getString("ext_order_id"),
                        rs.getBigDecimal("actual_total"),
                        rs.getString("currency")))
                .list();
    }

    /** 采购单的全部供应商订单 id（含拆单与被替换的旧 id）。 */
    public List<String> supplierOrderIds(String poNo) {
        return jdbc.sql(
                        "SELECT s.ext_order_id FROM supply_supplier_order s JOIN supply_purchase_order p ON p.id = s.po_id"
                                + " WHERE p.po_no = ?")
                .param(poNo)
                .query(String.class)
                .list();
    }

    /** 该连接全部采购单的单号、主供应商订单 id 与 supply_supplier_order 里的全部 id。 */
    public List<String> orderRefsOfConnection(String connectionId) {
        return jdbc.sql("SELECT po_no FROM supply_purchase_order WHERE connection_id = ? UNION"
                        + " SELECT ext_order_id FROM supply_purchase_order WHERE connection_id = ? AND ext_order_id IS NOT NULL UNION"
                        + " SELECT s.ext_order_id FROM supply_supplier_order s JOIN supply_purchase_order p ON p.id = s.po_id"
                        + " WHERE p.connection_id = ?")
                .params(connectionId, connectionId, connectionId)
                .query(String.class)
                .list();
    }

    // ---------------------------------------------------------------- 对账差异

    public record DiffRow(
            long id,
            long supplierId,
            String connectionId,
            LocalDate businessDay,
            String diffType,
            String refType,
            String refId,
            BigDecimal expected,
            BigDecimal actual,
            String currency,
            String status,
            LocalDate detectedOn,
            String note,
            Long resolvedBy,
            Instant resolvedAt,
            int version) {}

    private static DiffRow diff(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new DiffRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getString("connection_id"),
                rs.getObject("business_day", LocalDate.class),
                rs.getString("diff_type"),
                rs.getString("ref_type"),
                rs.getString("ref_id"),
                rs.getBigDecimal("expected_amount"),
                rs.getBigDecimal("actual_amount"),
                rs.getString("currency"),
                rs.getString("status"),
                rs.getObject("detected_on", LocalDate.class),
                rs.getString("note"),
                nullableLong(rs, "resolved_by"),
                instant(rs, "resolved_at"),
                rs.getInt("version"));
    }

    public Optional<DiffRow> findDiff(String connectionId, String diffType, String refType, String refId) {
        return jdbc.sql(
                        "SELECT * FROM supply_recon_diff WHERE connection_id = ? AND diff_type = ? AND ref_type = ? AND ref_id = ?")
                .params(connectionId, diffType, refType, refId)
                .query(WalletRepository::diff)
                .optional();
    }

    public Optional<DiffRow> findDiff(long id) {
        return jdbc.sql("SELECT * FROM supply_recon_diff WHERE id = ?")
                .param(id)
                .query(WalletRepository::diff)
                .optional();
    }

    public void insertDiff(DiffRow d, Instant now) {
        jdbc.sql("""
                        INSERT IGNORE INTO supply_recon_diff (id, supplier_id, connection_id, business_day, diff_type, ref_type, ref_id,
                          expected_amount, actual_amount, currency, status, detected_on, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)""")
                .params(
                        d.id(),
                        d.supplierId(),
                        d.connectionId(),
                        d.businessDay(),
                        d.diffType(),
                        d.refType(),
                        d.refId(),
                        d.expected(),
                        d.actual(),
                        d.currency(),
                        d.status(),
                        d.detectedOn(),
                        utc(now),
                        utc(now))
                .update();
    }

    /** 状态迁移（version 条件）；金额一并刷新为最新一次对账的值。 */
    public int moveDiff(
            long id,
            int version,
            String status,
            BigDecimal expected,
            BigDecimal actual,
            String note,
            Long operator,
            Instant now) {
        boolean closing = !"PENDING_NEXT_DAY".equals(status) && !"OPEN".equals(status);
        return jdbc.sql("""
                        UPDATE supply_recon_diff SET status = ?, expected_amount = COALESCE(?, expected_amount),
                          actual_amount = COALESCE(?, actual_amount), note = COALESCE(?, note), resolved_by = ?, resolved_at = ?,
                          version = version + 1, updated_at = ?
                        WHERE id = ? AND version = ?""")
                .params(
                        status,
                        expected,
                        actual,
                        note,
                        closing ? operator : null,
                        closing ? utc(now) : null,
                        utc(now),
                        id,
                        version)
                .update();
    }

    /** 某连接某业务日仍未结的差异。 */
    public List<DiffRow> pendingDiffs(String connectionId, LocalDate businessDay) {
        return jdbc.sql("SELECT * FROM supply_recon_diff WHERE connection_id = ? AND business_day = ?"
                        + " AND status IN ('PENDING_NEXT_DAY', 'OPEN')")
                .params(connectionId, businessDay)
                .query(WalletRepository::diff)
                .list();
    }

    public List<DiffRow> listDiffs(String status, String connectionId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM supply_recon_diff WHERE 1 = 1");
        sql.append(status == null ? " AND status IN ('PENDING_NEXT_DAY', 'OPEN')" : " AND status = :status");
        if (connectionId != null) {
            sql.append(" AND connection_id = :conn");
        }
        sql.append(" ORDER BY business_day DESC, id DESC LIMIT :limit");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("limit", limit);
        if (status != null) {
            spec = spec.param("status", status);
        }
        if (connectionId != null) {
            spec = spec.param("conn", connectionId);
        }
        return spec.query(WalletRepository::diff).list();
    }

    public long countDiffs(String status, String connectionId) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM supply_recon_diff WHERE status = :status");
        if (connectionId != null) {
            sql.append(" AND connection_id = :conn");
        }
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("status", status);
        if (connectionId != null) {
            spec = spec.param("conn", connectionId);
        }
        return spec.query(Long.class).single();
    }
}
