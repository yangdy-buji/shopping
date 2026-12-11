package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.utc;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 供应商发货（supply_shipment），按（采购单, 运单号）幂等。 */
@Repository
public class PurchaseShipmentRepository {

    private final JdbcClient jdbc;

    public PurchaseShipmentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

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
}
