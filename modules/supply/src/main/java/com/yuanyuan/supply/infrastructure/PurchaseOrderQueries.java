package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.utc;
import static com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PO_COLS;

import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 采购单的列表、对账与 SLA 扫描、看板计数（只读）。 */
@Repository
public class PurchaseOrderQueries {

    private final JdbcClient jdbc;

    public PurchaseOrderQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 某提供方在给定状态下的采购单（人工采购单工作台，S4），新的在前。 */
    public List<PoRow> listByProvider(String providerCode, Collection<String> statuses, int limit) {
        return jdbc.sql("SELECT " + PO_COLS + " FROM supply_purchase_order WHERE provider_code = :p AND status IN (:st)"
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit")
                .param("p", providerCode)
                .param("st", statuses)
                .param("limit", limit)
                .query(PurchaseOrderRepository::po)
                .list();
    }

    /** 受理后未终态的采购单（对账用，按最近更新先后）。 */
    /** 受理后未完结的采购单，按 id 游标翻页（afterId 不含）。 */
    public List<PoRow> openAfterAcceptance(long afterId, int limit) {
        return jdbc.sql("SELECT " + PO_COLS + " FROM supply_purchase_order"
                        + " WHERE status IN ('ACCEPTED', 'IN_FULFILLMENT', 'SHIPPED') AND id > ? ORDER BY id LIMIT ?")
                .params(afterId, limit)
                .query(PurchaseOrderRepository::po)
                .list();
    }

    /** 提交早于 before 仍未受理的采购单。 */
    public List<PoRow> notAcceptedSince(Instant before, int limit) {
        return jdbc.sql("SELECT " + PO_COLS + " FROM supply_purchase_order"
                        + " WHERE status IN ('SUBMITTING', 'AWAITING_PAYMENT', 'AWAITING_FUNDS', 'NEEDS_ACTION')"
                        + " AND submitted_at < ? ORDER BY submitted_at, id LIMIT ?")
                .params(utc(before), limit)
                .query(PurchaseOrderRepository::po)
                .list();
    }

    /** 受理早于 before 仍未发货的采购单。 */
    public List<PoRow> notShippedSince(Instant before, int limit) {
        return jdbc.sql(
                        "SELECT " + PO_COLS + " FROM supply_purchase_order"
                                + " WHERE status IN ('ACCEPTED', 'IN_FULFILLMENT') AND accepted_at < ? ORDER BY accepted_at, id LIMIT ?")
                .params(utc(before), limit)
                .query(PurchaseOrderRepository::po)
                .list();
    }

    /** 承诺发货时间已过仍未发货的采购单（未终态）。 */
    public List<PoRow> pastPromise(Instant now, int limit) {
        return jdbc.sql(
                        "SELECT " + PO_COLS + " FROM supply_purchase_order"
                                + " WHERE status IN ('PENDING', 'SUBMITTING', 'AWAITING_PAYMENT', 'AWAITING_FUNDS', 'NEEDS_ACTION',"
                                + " 'ACCEPTED', 'IN_FULFILLMENT') AND promised_ship_by < ? ORDER BY promised_ship_by, id LIMIT ?")
                .params(utc(now), limit)
                .query(PurchaseOrderRepository::po)
                .list();
    }

    /** 后台看板列表（状态、供应商、单号可空），新的在前。 */
    public List<PoRow> search(String status, Long supplierId, String keyword, int limit) {
        return jdbc.sql("SELECT " + PO_COLS + " FROM supply_purchase_order WHERE (:st IS NULL OR status = :st)"
                        + " AND (:sup IS NULL OR supplier_id = :sup)"
                        + " AND (:kw IS NULL OR po_no = :kw OR order_no = :kw OR delivery_no = :kw)"
                        + " ORDER BY created_at DESC, id DESC LIMIT :limit")
                .param("st", status)
                .param("sup", supplierId)
                .param("kw", keyword)
                .param("limit", limit)
                .query(PurchaseOrderRepository::po)
                .list();
    }

    /** 某状态集合里、给定时间列早于 before 的采购单数（看板积压指标）。column 只取本类常量。 */
    public long countOlderThan(Collection<String> statuses, String column, Instant before) {
        if (!List.of("created_at", "submitted_at", "accepted_at").contains(column)) {
            throw new IllegalArgumentException(column);
        }
        return jdbc.sql("SELECT COUNT(*) FROM supply_purchase_order WHERE status IN (:st) AND " + column + " < :before")
                .param("st", statuses)
                .param("before", utc(before))
                .query(Long.class)
                .single();
    }

    /** 未终态采购单按状态计数。 */
    public java.util.Map<String, Long> countOpenByStatus() {
        java.util.Map<String, Long> out = new java.util.TreeMap<>();
        jdbc.sql("SELECT status, COUNT(*) AS n FROM supply_purchase_order"
                        + " WHERE status NOT IN ('DELIVERED', 'CANCELLED', 'REJECTED') GROUP BY status")
                .query((rs, i) -> out.put(rs.getString("status"), rs.getLong("n")))
                .list();
        return out;
    }

    public long countAcceptedNotShippedBefore(Instant before) {
        return jdbc.sql("SELECT COUNT(*) FROM supply_purchase_order WHERE status IN ('ACCEPTED', 'IN_FULFILLMENT')"
                        + " AND accepted_at < ?")
                .param(utc(before))
                .query(Long.class)
                .single();
    }

    /** 近 since 以来有采购单的 offer（库存拉取的热度分层）。 */
    public java.util.Set<Long> offersOrderedSince(Instant since) {
        return new java.util.HashSet<>(jdbc.sql("SELECT DISTINCT l.offer_id FROM supply_purchase_order_line l"
                        + " JOIN supply_purchase_order p ON p.id = l.po_id WHERE p.created_at >= ?")
                .param(utc(since))
                .query(Long.class)
                .list());
    }
}
