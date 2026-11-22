package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.nullableLong;
import static com.yuanyuan.supply.infrastructure.Db.utc;
import static com.yuanyuan.supply.infrastructure.SupplierRepository.truncate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 异常工单 supply_exception。同一（类型, 对象）只有一张未结工单（open_key 唯一，结单时置空）。 */
@Repository
public class ExceptionRepository {

    private final JdbcClient jdbc;

    public ExceptionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ExceptionRow(
            long id,
            long supplierId,
            String type,
            String refType,
            String refId,
            String reasonCode,
            String detail,
            Long assignee,
            String status,
            String resolution,
            String resolveNote,
            Instant slaDueAt,
            Long resolvedBy,
            Instant resolvedAt,
            int version,
            Instant createdAt) {}

    private static final String COLS = "id, supplier_id, type, ref_type, ref_id, reason_code, detail, assignee, status,"
            + " resolution, resolve_note, sla_due_at, resolved_by, resolved_at, version, created_at";

    private static ExceptionRow row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new ExceptionRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getString("type"),
                rs.getString("ref_type"),
                rs.getString("ref_id"),
                rs.getString("reason_code"),
                rs.getString("detail"),
                nullableLong(rs, "assignee"),
                rs.getString("status"),
                rs.getString("resolution"),
                rs.getString("resolve_note"),
                instant(rs, "sla_due_at"),
                nullableLong(rs, "resolved_by"),
                instant(rs, "resolved_at"),
                rs.getInt("version"),
                instant(rs, "created_at"));
    }

    /** 开单；同类型同对象已有未结工单时不重复开，返回 false。 */
    public boolean open(
            long id,
            long supplierId,
            String type,
            String refType,
            String refId,
            String reasonCode,
            String detail,
            Instant slaDueAt,
            Instant now) {
        return jdbc.sql("""
                                INSERT IGNORE INTO supply_exception (id, supplier_id, type, ref_type, ref_id, reason_code, detail,
                                  open_key, status, sla_due_at, version, created_at, updated_at)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, 0, ?, ?)""")
                        .params(
                                id,
                                supplierId,
                                type,
                                refType,
                                refId,
                                truncate(reasonCode, 64),
                                truncate(detail, 500),
                                truncate(type + ":" + refType + ":" + refId, 160),
                                utc(slaDueAt),
                                utc(now),
                                utc(now))
                        .update()
                > 0;
    }

    public Optional<ExceptionRow> find(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM supply_exception WHERE id = ?")
                .param(id)
                .query(ExceptionRepository::row)
                .optional();
    }

    public List<ExceptionRow> findOpen(String type, String refType, String refId) {
        return jdbc.sql("SELECT " + COLS + " FROM supply_exception WHERE type = ? AND ref_type = ? AND ref_id = ?"
                        + " AND status IN ('OPEN', 'CLAIMED')")
                .params(type, refType, refId)
                .query(ExceptionRepository::row)
                .list();
    }

    /** 某对象的全部工单（含已处理），新的在前。 */
    public List<ExceptionRow> byRef(String refType, String refId) {
        return jdbc.sql("SELECT " + COLS + " FROM supply_exception WHERE ref_type = ? AND ref_id = ? ORDER BY id DESC")
                .params(refType, refId)
                .query(ExceptionRepository::row)
                .list();
    }

    public List<ExceptionRow> list(String status, String type, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM supply_exception WHERE 1 = 1");
        if (status != null) {
            sql.append(" AND status = :status");
        }
        if (type != null) {
            sql.append(" AND type = :type");
        }
        sql.append(" ORDER BY sla_due_at, id LIMIT :limit");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("limit", limit);
        if (status != null) {
            spec = spec.param("status", status);
        }
        if (type != null) {
            spec = spec.param("type", type);
        }
        return spec.query(ExceptionRepository::row).list();
    }

    public int claim(long id, int version, long assignee, Instant now) {
        return jdbc.sql(
                        "UPDATE supply_exception SET status = 'CLAIMED', assignee = ?, version = version + 1, updated_at = ?"
                                + " WHERE id = ? AND version = ? AND status IN ('OPEN', 'CLAIMED')")
                .params(assignee, utc(now), id, version)
                .update();
    }

    public int resolve(long id, int version, String resolution, String note, Long operatorId, Instant now) {
        return jdbc.sql(
                        "UPDATE supply_exception SET status = 'RESOLVED', resolution = ?, resolve_note = ?, resolved_by = ?,"
                                + " resolved_at = ?, open_key = NULL, version = version + 1, updated_at = ?"
                                + " WHERE id = ? AND version = ? AND status IN ('OPEN', 'CLAIMED')")
                .params(resolution, truncate(note, 500), operatorId, utc(now), utc(now), id, version)
                .update();
    }

    public long countOpen() {
        return jdbc.sql("SELECT COUNT(*) FROM supply_exception WHERE status IN ('OPEN', 'CLAIMED')")
                .query(Long.class)
                .single();
    }

    public long countOpen(String type) {
        return jdbc.sql("SELECT COUNT(*) FROM supply_exception WHERE type = ? AND status IN ('OPEN', 'CLAIMED')")
                .param(type)
                .query(Long.class)
                .single();
    }
}
