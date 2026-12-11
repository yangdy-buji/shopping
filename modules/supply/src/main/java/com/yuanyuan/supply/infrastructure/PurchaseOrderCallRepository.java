package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.utc;
import static com.yuanyuan.supply.infrastructure.SupplierRepository.truncate;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 对供应商的调用轨迹（supply_po_call），只追加。 */
@Repository
public class PurchaseOrderCallRepository {

    private final JdbcClient jdbc;

    public PurchaseOrderCallRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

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
}
