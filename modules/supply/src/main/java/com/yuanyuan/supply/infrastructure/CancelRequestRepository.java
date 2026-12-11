package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.utc;
import static com.yuanyuan.supply.infrastructure.SupplierRepository.truncate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 取消请求（supply_cancel_request）。 */
@Repository
public class CancelRequestRepository {

    private final JdbcClient jdbc;

    public CancelRequestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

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
                .query(CancelRequestRepository::cancel)
                .optional();
    }

    /** 待处理的取消请求，按 id 游标翻页（afterId 不含）。 */
    public List<CancelRow> pendingCancels(long afterId, int limit) {
        return jdbc.sql("SELECT " + CANCEL_COLS + " FROM supply_cancel_request WHERE status = 'PENDING' AND id > ?"
                        + " ORDER BY id LIMIT ?")
                .params(afterId, limit)
                .query(CancelRequestRepository::cancel)
                .list();
    }

    public List<CancelRow> pendingCancelsOf(String poNo) {
        return jdbc.sql("SELECT " + CANCEL_COLS + " FROM supply_cancel_request WHERE po_no = ? AND status = 'PENDING'")
                .param(poNo)
                .query(CancelRequestRepository::cancel)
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
