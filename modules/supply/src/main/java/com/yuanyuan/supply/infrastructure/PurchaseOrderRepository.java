package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.utc;
import static com.yuanyuan.supply.infrastructure.SupplierRepository.truncate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 采购单、行、供应商订单、发货、调用轨迹与取消请求（supply_purchase_order*、supply_supplier_order、supply_shipment、supply_po_call、supply_cancel_request）。 */
@Repository
public class PurchaseOrderRepository {

    private final JdbcClient jdbc;

    public PurchaseOrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 采购单

    public record PoRow(
            long id,
            String poNo,
            String rootPoNo,
            String deliveryNo,
            int routeSeq,
            String fulfillmentNo,
            String orderNo,
            long sellerId,
            long supplierId,
            String providerCode,
            String connectionId,
            String bizCode,
            long warehouseId,
            String mode,
            byte[] shipToEnc,
            String shipToState,
            String shipToZip3,
            int addressVersion,
            String addressChangeNo,
            String status,
            BigDecimal expectedTotal,
            BigDecimal maxAcceptableTotal,
            BigDecimal actualTotal,
            String currency,
            String adapterState,
            String extOrderId,
            BigDecimal payable,
            int attempt,
            Instant nextAttemptAt,
            Instant leaseUntil,
            String lastAction,
            String lastError,
            String rejectCode,
            Instant promisedShipBy,
            Instant submittedAt,
            Instant acceptedAt,
            Instant shippedAt,
            Instant deliveredAt,
            Instant closedAt,
            int version,
            Instant createdAt) {}

    private static final String PO_COLS = "id, po_no, root_po_no, delivery_no, route_seq, fulfillment_no, order_no,"
            + " seller_id, supplier_id, provider_code, connection_id, biz_code, warehouse_id, mode, ship_to_enc,"
            + " ship_to_state, ship_to_zip3, address_version, address_change_no, status, expected_total,"
            + " max_acceptable_total, actual_total, currency, adapter_state, ext_order_id, payable, attempt,"
            + " next_attempt_at, lease_until, last_action, last_error, reject_code, promised_ship_by, submitted_at,"
            + " accepted_at, shipped_at, delivered_at, closed_at, version, created_at";

    private static PoRow po(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new PoRow(
                rs.getLong("id"),
                rs.getString("po_no"),
                rs.getString("root_po_no"),
                rs.getString("delivery_no"),
                rs.getInt("route_seq"),
                rs.getString("fulfillment_no"),
                rs.getString("order_no"),
                rs.getLong("seller_id"),
                rs.getLong("supplier_id"),
                rs.getString("provider_code"),
                rs.getString("connection_id"),
                rs.getString("biz_code"),
                rs.getLong("warehouse_id"),
                rs.getString("mode"),
                rs.getBytes("ship_to_enc"),
                rs.getString("ship_to_state"),
                rs.getString("ship_to_zip3"),
                rs.getInt("address_version"),
                rs.getString("address_change_no"),
                rs.getString("status"),
                rs.getBigDecimal("expected_total"),
                rs.getBigDecimal("max_acceptable_total"),
                rs.getBigDecimal("actual_total"),
                rs.getString("currency"),
                rs.getString("adapter_state"),
                rs.getString("ext_order_id"),
                rs.getBigDecimal("payable"),
                rs.getInt("attempt"),
                instant(rs, "next_attempt_at"),
                instant(rs, "lease_until"),
                rs.getString("last_action"),
                rs.getString("last_error"),
                rs.getString("reject_code"),
                instant(rs, "promised_ship_by"),
                instant(rs, "submitted_at"),
                instant(rs, "accepted_at"),
                instant(rs, "shipped_at"),
                instant(rs, "delivered_at"),
                instant(rs, "closed_at"),
                rs.getInt("version"),
                instant(rs, "created_at"));
    }

    /** 插入；（delivery_no, route_seq）或 po_no 重复时抛 DuplicateKeyException。 */
    public void insertPo(PoRow r, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_purchase_order (id, po_no, root_po_no, delivery_no, route_seq, fulfillment_no,
                          order_no, seller_id, supplier_id, provider_code, connection_id, biz_code, warehouse_id, mode,
                          ship_to_enc, ship_to_state, ship_to_zip3, address_version, status, expected_total,
                          max_acceptable_total, currency, attempt, next_attempt_at, promised_ship_by, version, created_at,
                          updated_at)
                        VALUES (:id, :po, :root, :delivery, :seq, :ful, :order, :seller, :sup, :provider, :conn, :biz, :wh,
                          :mode, :ship, :state, :zip3, :addrv, :status, :expected, :max, :cur, 0, :next, :promised, 0,
                          :now, :now)""")
                .param("id", r.id())
                .param("po", r.poNo())
                .param("root", r.rootPoNo())
                .param("delivery", r.deliveryNo())
                .param("seq", r.routeSeq())
                .param("ful", r.fulfillmentNo())
                .param("order", r.orderNo())
                .param("seller", r.sellerId())
                .param("sup", r.supplierId())
                .param("provider", r.providerCode())
                .param("conn", r.connectionId())
                .param("biz", r.bizCode())
                .param("wh", r.warehouseId())
                .param("mode", r.mode())
                .param("ship", r.shipToEnc())
                .param("state", r.shipToState())
                .param("zip3", r.shipToZip3())
                .param("addrv", r.addressVersion())
                .param("status", r.status())
                .param("expected", r.expectedTotal())
                .param("max", r.maxAcceptableTotal())
                .param("cur", r.currency())
                .param("next", utc(r.nextAttemptAt()))
                .param("promised", utc(r.promisedShipBy()))
                .param("now", utc(now))
                .update();
    }

    public Optional<PoRow> findPo(long id) {
        return jdbc.sql("SELECT " + PO_COLS + " FROM supply_purchase_order WHERE id = ?")
                .param(id)
                .query(PurchaseOrderRepository::po)
                .optional();
    }

    public Optional<PoRow> findPo(String poNo) {
        return jdbc.sql("SELECT " + PO_COLS + " FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(PurchaseOrderRepository::po)
                .optional();
    }

    /** 发货单当前（route_seq 最大）的采购单。 */
    public Optional<PoRow> currentForDelivery(String deliveryNo) {
        return jdbc.sql("SELECT " + PO_COLS
                        + " FROM supply_purchase_order WHERE delivery_no = ? ORDER BY route_seq DESC LIMIT 1")
                .param(deliveryNo)
                .query(PurchaseOrderRepository::po)
                .optional();
    }

    public List<PoRow> allForDelivery(String deliveryNo) {
        return jdbc.sql("SELECT " + PO_COLS + " FROM supply_purchase_order WHERE delivery_no = ? ORDER BY route_seq")
                .param(deliveryNo)
                .query(PurchaseOrderRepository::po)
                .list();
    }

    public List<PoRow> listByOrder(String orderNo) {
        return jdbc.sql("SELECT " + PO_COLS + " FROM supply_purchase_order WHERE order_no = ? ORDER BY created_at, id")
                .param(orderNo)
                .query(PurchaseOrderRepository::po)
                .list();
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

    /** 提交循环到期的采购单 id（未被租约占用）。 */
    public List<Long> dueForSubmit(Collection<String> statuses, Instant now, int limit) {
        return jdbc.sql("SELECT id FROM supply_purchase_order WHERE status IN (:st) AND next_attempt_at <= :now"
                        + " AND (lease_until IS NULL OR lease_until < :now) ORDER BY next_attempt_at, id LIMIT :limit")
                .param("st", statuses)
                .param("now", utc(now))
                .param("limit", limit)
                .query(Long.class)
                .list();
    }

    /**
     * 认领：到期且未被占用时占用租约并 version + 1（之后的写回都以新版本为条件）；影响 0 行表示别的 worker 已认领或已不到期。
     */
    public int claim(long id, int version, Instant now, Instant leaseUntil) {
        return jdbc.sql(
                        "UPDATE supply_purchase_order SET lease_until = :lease, version = version + 1, updated_at = :now"
                                + " WHERE id = :id AND version = :v AND next_attempt_at <= :now"
                                + " AND (lease_until IS NULL OR lease_until < :now)")
                .param("lease", utc(leaseUntil))
                .param("now", utc(now))
                .param("id", id)
                .param("v", version)
                .update();
    }

    /** 写回一次外部调用的结果（条件 status + version）；lease 释放。 */
    /**
     * 运费预询价（平台 SPI 计划 S3c，platform-spi #348）：选中的物流方式、预询运费与运费上限。三列都空 = 没有预询。
     */
    public record FreightQuoteRow(String shippingOption, BigDecimal quotedFreight, BigDecimal maxAcceptableFreight) {}

    public Optional<FreightQuoteRow> freightQuote(long id) {
        return jdbc.sql("SELECT shipping_option, quoted_freight, max_acceptable_freight FROM supply_purchase_order"
                        + " WHERE id = ? AND quoted_freight IS NOT NULL")
                .param(id)
                .query((rs, i) -> new FreightQuoteRow(
                        rs.getString("shipping_option"),
                        rs.getBigDecimal("quoted_freight"),
                        rs.getBigDecimal("max_acceptable_freight")))
                .optional();
    }

    /**
     * 写入预询结果并把预期总额、可接受上限改为「货款 + 运费」口径；只在还没有预询过时生效（与状态写回在同一事务里，调用方先做条件迁移）。
     */
    public int applyFreightQuote(
            long id,
            String shippingOption,
            BigDecimal quotedFreight,
            BigDecimal maxAcceptableFreight,
            BigDecimal expectedTotal,
            BigDecimal maxAcceptableTotal,
            Instant now) {
        return jdbc.sql("UPDATE supply_purchase_order SET shipping_option = ?, quoted_freight = ?,"
                        + " max_acceptable_freight = ?, expected_total = ?, max_acceptable_total = ?, updated_at = ?"
                        + " WHERE id = ? AND quoted_freight IS NULL")
                .params(
                        shippingOption,
                        quotedFreight,
                        maxAcceptableFreight,
                        expectedTotal,
                        maxAcceptableTotal,
                        utc(now),
                        id)
                .update();
    }

    public record PoUpdate(
            String status,
            String adapterState,
            boolean resetAdapterState,
            String extOrderId,
            BigDecimal payable,
            BigDecimal actualTotal,
            Integer attemptDelta,
            Instant nextAttemptAt,
            String lastAction,
            String lastError,
            String rejectCode,
            Instant submittedAt,
            Instant acceptedAt,
            Instant shippedAt,
            Instant deliveredAt,
            Instant closedAt) {

        public PoUpdate withShipped(Instant t) {
            return new PoUpdate(
                    status,
                    adapterState,
                    resetAdapterState,
                    extOrderId,
                    payable,
                    actualTotal,
                    attemptDelta,
                    nextAttemptAt,
                    lastAction,
                    lastError,
                    rejectCode,
                    submittedAt,
                    acceptedAt,
                    t,
                    deliveredAt,
                    closedAt);
        }

        public PoUpdate withDelivered(Instant t) {
            return new PoUpdate(
                    status,
                    adapterState,
                    resetAdapterState,
                    extOrderId,
                    payable,
                    actualTotal,
                    attemptDelta,
                    nextAttemptAt,
                    lastAction,
                    lastError,
                    rejectCode,
                    submittedAt,
                    acceptedAt,
                    shippedAt,
                    t,
                    closedAt);
        }

        public static PoUpdate of(String status) {
            return new PoUpdate(
                    status, null, false, null, null, null, null, null, null, null, null, null, null, null, null, null);
        }
    }

    /**
     * 条件更新（WHERE status = ? AND version = ?）。nextAttemptAt 为 null 时置空（离开提交循环）；其他为 null 的字段保持原值。
     *
     * @return 影响行数（0 = 冲突）
     */
    public int update(long id, String fromStatus, int version, PoUpdate u, Instant now) {
        return jdbc.sql("""
                        UPDATE supply_purchase_order SET
                          status = :status,
                          adapter_state = IF(:reset = 1, NULL, COALESCE(:state, adapter_state)),
                          ext_order_id = COALESCE(:ext, ext_order_id),
                          payable = COALESCE(:payable, payable),
                          actual_total = COALESCE(:actual, actual_total),
                          attempt = attempt + :attempt,
                          next_attempt_at = :next,
                          lease_until = NULL,
                          last_action = COALESCE(:action, last_action),
                          last_error = :error,
                          reject_code = COALESCE(:reject, reject_code),
                          submitted_at = COALESCE(submitted_at, :submitted),
                          accepted_at = COALESCE(accepted_at, :accepted),
                          shipped_at = COALESCE(shipped_at, :shipped),
                          delivered_at = COALESCE(delivered_at, :delivered),
                          closed_at = COALESCE(closed_at, :closed),
                          version = version + 1,
                          updated_at = :now
                        WHERE id = :id AND status = :from AND version = :v""")
                .param("status", u.status())
                .param("reset", u.resetAdapterState() ? 1 : 0)
                .param("state", u.adapterState())
                .param("ext", u.extOrderId())
                .param("payable", u.payable())
                .param("actual", u.actualTotal())
                .param("attempt", u.attemptDelta() == null ? 0 : u.attemptDelta())
                .param("next", utc(u.nextAttemptAt()))
                .param("action", u.lastAction())
                .param("error", truncate(u.lastError(), 255))
                .param("reject", u.rejectCode())
                .param("submitted", utc(u.submittedAt()))
                .param("accepted", utc(u.acceptedAt()))
                .param("shipped", utc(u.shippedAt()))
                .param("delivered", utc(u.deliveredAt()))
                .param("closed", utc(u.closedAt()))
                .param("now", utc(now))
                .param("id", id)
                .param("from", fromStatus)
                .param("v", version)
                .update();
    }

    /**
     * 不改状态与版本、只调整提交循环时间（取消等待中暂停、Webhook 催促）；按状态条件，且只在没有被提交循环认领时生效
     * （认领期间由提交循环写回决定下次时间，避免与它的条件更新冲突）。
     */
    public int reschedule(long id, String status, Instant nextAttemptAt, Instant now) {
        return jdbc.sql("UPDATE supply_purchase_order SET next_attempt_at = ?, updated_at = ?"
                        + " WHERE id = ? AND status = ? AND (lease_until IS NULL OR lease_until < ?)")
                .params(utc(nextAttemptAt), utc(now), id, status, utc(now))
                .update();
    }

    public int updateShipTo(
            long id,
            String status,
            int version,
            byte[] enc,
            String state,
            String zip3,
            int addressVersion,
            String changeNo,
            Instant now) {
        return jdbc.sql("UPDATE supply_purchase_order SET ship_to_enc = ?, ship_to_state = ?, ship_to_zip3 = ?,"
                        + " address_version = ?, address_change_no = ?, version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND status = ? AND version = ?")
                .params(enc, state, zip3, addressVersion, changeNo, utc(now), id, status, version)
                .update();
    }

    // ---------------------------------------------------------------- 对账与 SLA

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

    // ---------------------------------------------------------------- 行

    public record LineRow(
            long id,
            long supplierId,
            long poId,
            String lineNo,
            long itemId,
            long offerId,
            long bindingId,
            long sourceVariantId,
            String extVariantId,
            int orderQty,
            int qty,
            BigDecimal expectedUnitCost,
            BigDecimal actualUnitCost,
            String currency) {}

    public void insertLine(LineRow r, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_purchase_order_line (id, supplier_id, po_id, line_no, item_id, offer_id, binding_id,
                          source_variant_id, ext_variant_id, order_qty, qty, expected_unit_cost, currency, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(
                        r.id(),
                        r.supplierId(),
                        r.poId(),
                        r.lineNo(),
                        r.itemId(),
                        r.offerId(),
                        r.bindingId(),
                        r.sourceVariantId(),
                        r.extVariantId(),
                        r.orderQty(),
                        r.qty(),
                        r.expectedUnitCost(),
                        r.currency(),
                        utc(now))
                .update();
    }

    public List<LineRow> lines(long poId) {
        return jdbc.sql("SELECT id, supplier_id, po_id, line_no, item_id, offer_id, binding_id, source_variant_id,"
                        + " ext_variant_id, order_qty, qty, expected_unit_cost, actual_unit_cost, currency"
                        + " FROM supply_purchase_order_line WHERE po_id = ? ORDER BY id")
                .param(poId)
                .query((rs, i) -> new LineRow(
                        rs.getLong("id"),
                        rs.getLong("supplier_id"),
                        rs.getLong("po_id"),
                        rs.getString("line_no"),
                        rs.getLong("item_id"),
                        rs.getLong("offer_id"),
                        rs.getLong("binding_id"),
                        rs.getLong("source_variant_id"),
                        rs.getString("ext_variant_id"),
                        rs.getInt("order_qty"),
                        rs.getInt("qty"),
                        rs.getBigDecimal("expected_unit_cost"),
                        rs.getBigDecimal("actual_unit_cost"),
                        rs.getString("currency")))
                .list();
    }

    public void setActualUnitCost(long lineId, BigDecimal unitCost) {
        jdbc.sql("UPDATE supply_purchase_order_line SET actual_unit_cost = ? WHERE id = ?")
                .params(unitCost, lineId)
                .update();
    }

    /** 同一发货单历次采购单用过的绑定（换源时排除）。 */
    public List<Long> bindingsUsedByDelivery(String deliveryNo) {
        return jdbc.sql("SELECT DISTINCT l.binding_id FROM supply_purchase_order_line l"
                        + " JOIN supply_purchase_order p ON p.id = l.po_id WHERE p.delivery_no = ?")
                .param(deliveryNo)
                .query(Long.class)
                .list();
    }

    // ---------------------------------------------------------------- 供应商订单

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

    // ---------------------------------------------------------------- 发货

    public record ShipmentRow(
            long id,
            long poId,
            String extCarrierName,
            String carrierCode,
            String trackingNo,
            String previousTrackingNo,
            String status,
            String linesJson,
            Instant shippedAt,
            Instant deliveredAt) {}

    /** 新增发货；（采购单, 运单号）已存在返回 false（幂等）。 */
    public boolean insertShipment(
            long id,
            long supplierId,
            long poId,
            Long supplierOrderId,
            String extOrderId,
            String extCarrierName,
            String carrierCode,
            String trackingNo,
            String previousTrackingNo,
            String linesJson,
            Instant shippedAt,
            Instant now) {
        return jdbc.sql("""
                                INSERT IGNORE INTO supply_shipment (id, supplier_id, po_id, supplier_order_id, ext_order_id,
                                  ext_carrier_name, carrier_code, tracking_no, previous_tracking_no, status, line_items, shipped_at,
                                  version, created_at, updated_at)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'SHIPPED', ?, ?, 0, ?, ?)""")
                        .params(
                                id,
                                supplierId,
                                poId,
                                supplierOrderId,
                                extOrderId,
                                extCarrierName,
                                carrierCode,
                                trackingNo,
                                previousTrackingNo,
                                linesJson,
                                utc(shippedAt),
                                utc(now),
                                utc(now))
                        .update()
                > 0;
    }

    public void markShipmentReplaced(long poId, String trackingNo, Instant now) {
        jdbc.sql("UPDATE supply_shipment SET status = 'REPLACED', version = version + 1, updated_at = ?"
                        + " WHERE po_id = ? AND tracking_no = ? AND status = 'SHIPPED'")
                .params(utc(now), poId, trackingNo)
                .update();
    }

    /** 未签收的发货标为签收；返回这些运单号。 */
    public List<String> markShipmentsDelivered(long poId, Instant deliveredAt, Instant now) {
        List<String> open = jdbc.sql("SELECT tracking_no FROM supply_shipment WHERE po_id = ? AND status = 'SHIPPED'")
                .param(poId)
                .query(String.class)
                .list();
        jdbc.sql(
                        "UPDATE supply_shipment SET status = 'DELIVERED', delivered_at = ?, version = version + 1, updated_at = ?"
                                + " WHERE po_id = ? AND status = 'SHIPPED'")
                .params(utc(deliveredAt), utc(now), poId)
                .update();
        return open;
    }

    public List<ShipmentRow> shipments(long poId) {
        return jdbc.sql(
                        "SELECT id, po_id, ext_carrier_name, carrier_code, tracking_no, previous_tracking_no, status, line_items,"
                                + " shipped_at, delivered_at FROM supply_shipment WHERE po_id = ? ORDER BY id")
                .param(poId)
                .query((rs, i) -> new ShipmentRow(
                        rs.getLong("id"),
                        rs.getLong("po_id"),
                        rs.getString("ext_carrier_name"),
                        rs.getString("carrier_code"),
                        rs.getString("tracking_no"),
                        rs.getString("previous_tracking_no"),
                        rs.getString("status"),
                        rs.getString("line_items"),
                        instant(rs, "shipped_at"),
                        instant(rs, "delivered_at")))
                .list();
    }

    // ---------------------------------------------------------------- 调用轨迹

    public void insertCall(
            long id, long supplierId, long poId, String poNo, String op, String outcome, String detail, Instant now) {
        jdbc.sql("INSERT INTO supply_po_call (id, supplier_id, po_id, po_no, operation, outcome, detail, created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, supplierId, poId, poNo, op, truncate(outcome, 32), truncate(detail, 255), utc(now))
                .update();
    }

    public record CallRow(String operation, String outcome, String detail, Instant createdAt) {}

    /** 调用轨迹明细（后台详情），按发生顺序。 */
    public List<CallRow> calls(long poId) {
        return jdbc.sql("SELECT operation, outcome, detail, created_at FROM supply_po_call WHERE po_id = ? ORDER BY id")
                .param(poId)
                .query((rs, i) -> new CallRow(
                        rs.getString("operation"),
                        rs.getString("outcome"),
                        rs.getString("detail"),
                        instant(rs, "created_at")))
                .list();
    }

    /** 调用轨迹「操作:结果」按发生顺序。 */
    public List<String> callTrail(long poId) {
        return jdbc.sql("SELECT CONCAT(operation, ':', outcome) FROM supply_po_call WHERE po_id = ? ORDER BY id")
                .param(poId)
                .query(String.class)
                .list();
    }

    // ---------------------------------------------------------------- 取消请求

    public record CancelRow(
            long id,
            long supplierId,
            String requestNo,
            String poNo,
            String deliveryNo,
            String linesJson,
            String status,
            String detail,
            int version) {}

    private static final String CANCEL_COLS =
            "id, supplier_id, request_no, po_no, delivery_no, line_items, status, detail, version";

    private static CancelRow cancel(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new CancelRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getString("request_no"),
                rs.getString("po_no"),
                rs.getString("delivery_no"),
                rs.getString("line_items"),
                rs.getString("status"),
                rs.getString("detail"),
                rs.getInt("version"));
    }

    public void insertCancel(CancelRow r, Instant resolvedAt, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_cancel_request (id, supplier_id, request_no, po_no, delivery_no, line_items, status,
                          detail, resolved_at, version, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)""")
                .params(
                        r.id(),
                        r.supplierId(),
                        r.requestNo(),
                        r.poNo(),
                        r.deliveryNo(),
                        r.linesJson(),
                        r.status(),
                        truncate(r.detail(), 255),
                        utc(resolvedAt),
                        utc(now),
                        utc(now))
                .update();
    }

    public Optional<CancelRow> findCancel(String requestNo) {
        return jdbc.sql("SELECT " + CANCEL_COLS + " FROM supply_cancel_request WHERE request_no = ?")
                .param(requestNo)
                .query(PurchaseOrderRepository::cancel)
                .optional();
    }

    /** 待处理的取消请求，按 id 游标翻页（afterId 不含）。 */
    public List<CancelRow> pendingCancels(long afterId, int limit) {
        return jdbc.sql("SELECT " + CANCEL_COLS + " FROM supply_cancel_request WHERE status = 'PENDING' AND id > ?"
                        + " ORDER BY id LIMIT ?")
                .params(afterId, limit)
                .query(PurchaseOrderRepository::cancel)
                .list();
    }

    public List<CancelRow> pendingCancelsOf(String poNo) {
        return jdbc.sql("SELECT " + CANCEL_COLS + " FROM supply_cancel_request WHERE po_no = ? AND status = 'PENDING'")
                .param(poNo)
                .query(PurchaseOrderRepository::cancel)
                .list();
    }

    public int resolveCancel(long id, int version, String status, String detail, Instant now) {
        return jdbc.sql(
                        "UPDATE supply_cancel_request SET status = ?, detail = ?, resolved_at = ?, version = version + 1,"
                                + " updated_at = ? WHERE id = ? AND version = ? AND status = 'PENDING'")
                .params(status, truncate(detail, 255), utc(now), utc(now), id, version)
                .update();
    }
}
