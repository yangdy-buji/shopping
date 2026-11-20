package com.yuanyuan.agent.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 素材库表 agt_asset、agt_asset_usage（V202612229344）与转存队列 agt_asset_rehost（V202612229358，G1b）的读写；
 * 时间参数一律 UTC LocalDateTime，授权范围为 JSON 数组文本。
 */
@Repository
public class AssetRepository {

    private final JdbcClient jdbc;

    public AssetRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record AssetRow(
            long id,
            String type,
            String sourceUrl,
            String s3Key,
            String dedupHash,
            String sha256,
            Integer width,
            Integer height,
            String source,
            String sourceRef,
            String licenseScopeJson,
            String licenseNote,
            LocalDateTime licenseExpiresAt,
            Long productId,
            String status,
            int usageCount,
            int version,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            String rehostStatus,
            Long duplicateOf) {}

    /** 转存队列一行（agt_asset_rehost）。 */
    public record RehostRow(long assetId, String status, int attempts, LocalDateTime nextAt, int version) {}

    public record UsageRow(long assetId, String refType, String refId, String usageScope, LocalDateTime createdAt) {}

    private static final String COLUMNS = """
            a.id, a.type, a.source_url, a.s3_key, a.dedup_hash, a.sha256, a.width, a.height, a.source, a.source_ref,
            a.license_scope, a.license_note, a.license_expires_at, a.product_id, a.status, a.version, a.created_at, a.updated_at,
            r.status AS rehost_status, r.duplicate_of,
            (SELECT COUNT(*) FROM agt_asset_usage u WHERE u.asset_id = a.id) AS usage_count""";

    private static final String FROM = " FROM agt_asset a LEFT JOIN agt_asset_rehost r ON r.asset_id = a.id";

    /** 按去重键插入；已存在时什么都不改（不覆盖授权），返回是否新插入。 */
    public boolean insertIfAbsent(AssetRow r, long operatorId, LocalDateTime now) {
        return jdbc.sql("""
                        INSERT INTO agt_asset (id, type, source_url, s3_key, dedup_hash, sha256, width, height, source, source_ref,
                          license_scope, license_note, license_expires_at, product_id, status, version, created_by, updated_by, created_at, updated_at)
                        VALUES (:id, :type, :url, :key, :dedup, :sha, :w, :h, :source, :ref, :scope, :note, :exp, :product, 'ACTIVE', 0,
                          :op, :op, :now, :now)
                        ON DUPLICATE KEY UPDATE id = id""")
                        .param("id", r.id())
                        .param("type", r.type())
                        .param("url", r.sourceUrl())
                        .param("key", r.s3Key())
                        .param("dedup", r.dedupHash())
                        .param("sha", r.sha256())
                        .param("w", r.width())
                        .param("h", r.height())
                        .param("source", r.source())
                        .param("ref", r.sourceRef())
                        .param("scope", r.licenseScopeJson())
                        .param("note", r.licenseNote())
                        .param("exp", r.licenseExpiresAt())
                        .param("product", r.productId())
                        .param("op", operatorId)
                        .param("now", now)
                        .update()
                == 1;
    }

    public Optional<AssetRow> find(long id) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + " WHERE a.id = ?")
                .param(id)
                .query((rs, n) -> row(rs))
                .optional();
    }

    public Optional<AssetRow> findByDedup(String dedupHash) {
        return jdbc.sql("SELECT " + COLUMNS + FROM + " WHERE a.dedup_hash = ?")
                .param(dedupHash)
                .query((rs, n) -> row(rs))
                .optional();
    }

    public List<AssetRow> findAll(List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + FROM + " WHERE a.id IN (:ids)")
                .param("ids", ids)
                .query((rs, n) -> row(rs))
                .list();
    }

    /**
     * @param sourcePrefix 以 ':' 结尾时按前缀，否则精确匹配；可空
     * @param scope 授权范围含此项（JSON_CONTAINS）；可空
     */
    public List<AssetRow> list(String source, String status, String scope, Long productId, int limit, int offset) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        Map<String, Object> params = new java.util.HashMap<>();
        filters(source, status, scope, productId, where, params);
        var spec = jdbc.sql("SELECT " + COLUMNS + FROM + where + " ORDER BY a.created_at DESC, a.id DESC LIMIT " + limit
                + " OFFSET " + offset);
        for (var e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query((rs, n) -> row(rs)).list();
    }

    public long count(String source, String status, String scope, Long productId) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        Map<String, Object> params = new java.util.HashMap<>();
        filters(source, status, scope, productId, where, params);
        var spec = jdbc.sql("SELECT COUNT(*) FROM agt_asset a" + where);
        for (var e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(Long.class).single();
    }

    private static void filters(
            String source,
            String status,
            String scope,
            Long productId,
            StringBuilder where,
            Map<String, Object> params) {
        if (source != null && !source.isBlank()) {
            if (source.endsWith(":")) {
                where.append(" AND a.source LIKE :source");
                params.put("source", source.replace("%", "").replace("_", "\\_") + "%");
            } else {
                where.append(" AND a.source = :source");
                params.put("source", source);
            }
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND a.status = :status");
            params.put("status", status);
        }
        if (scope != null) {
            where.append(" AND JSON_CONTAINS(a.license_scope, JSON_QUOTE(:scope))");
            params.put("scope", scope);
        }
        if (productId != null) {
            where.append(" AND a.product_id = :product");
            params.put("product", productId);
        }
    }

    /** 条件更新授权（WHERE version）；影响 0 行即冲突。 */
    public boolean updateLicense(
            long id,
            String scopeJson,
            String note,
            LocalDateTime expiresAt,
            String status,
            int expectedVersion,
            long operatorId,
            LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_asset SET license_scope = :scope, license_note = :note, license_expires_at = :exp, status = :status,
                          version = version + 1, updated_by = :op, updated_at = :now
                        WHERE id = :id AND version = :v""")
                        .param("scope", scopeJson)
                        .param("note", note)
                        .param("exp", expiresAt)
                        .param("status", status)
                        .param("op", operatorId)
                        .param("now", now)
                        .param("id", id)
                        .param("v", expectedVersion)
                        .update()
                == 1;
    }

    // ---------------------------------------------------------------- 转存队列（G1b）

    /** 内容 sha256 相同、本身不是重复项的最早一行（不含 excludeId）。 */
    public Optional<AssetRow> findCanonicalBySha(String sha256, long excludeId) {
        return jdbc.sql(
                        "SELECT " + COLUMNS + FROM
                                + " WHERE a.sha256 = ? AND a.id <> ? AND r.duplicate_of IS NULL ORDER BY a.created_at, a.id LIMIT 1")
                .params(sha256, excludeId)
                .query((rs, n) -> row(rs))
                .optional();
    }

    /** 入队（已在队列里则不动）。 */
    public void enqueueRehost(long assetId, LocalDateTime now) {
        jdbc.sql("""
                        INSERT IGNORE INTO agt_asset_rehost (asset_id, status, attempts, next_at, version, created_at, updated_at)
                        VALUES (?, 'PENDING', 0, ?, 0, ?, ?)""").params(assetId, now, now, now).update();
    }

    public Optional<RehostRow> findRehost(long assetId) {
        return jdbc.sql("SELECT asset_id, status, attempts, next_at, version FROM agt_asset_rehost WHERE asset_id = ?")
                .param(assetId)
                .query((rs, n) -> rehostRow(rs))
                .optional();
    }

    /** 到期的 PENDING 行（按 next_at）。 */
    public List<RehostRow> dueRehosts(LocalDateTime now, int limit) {
        return jdbc.sql("""
                        SELECT asset_id, status, attempts, next_at, version FROM agt_asset_rehost
                        WHERE status = 'PENDING' AND next_at <= ? ORDER BY next_at, asset_id LIMIT ?""").params(now, limit).query((rs, n) -> rehostRow(rs)).list();
    }

    /** 认领：把 next_at 推到租约到期时间（条件更新 version）；成功返回新 version，被别人认领返回空。 */
    public Optional<Integer> claimRehost(RehostRow r, LocalDateTime leaseUntil, LocalDateTime now) {
        int n = jdbc.sql("""
                        UPDATE agt_asset_rehost SET next_at = ?, version = version + 1, updated_at = ?
                        WHERE asset_id = ? AND version = ? AND status = 'PENDING'""").params(leaseUntil, now, r.assetId(), r.version()).update();
        return n == 1 ? Optional.of(r.version() + 1) : Optional.empty();
    }

    /**
     * 转存成功：回填素材的对象 key、sha256、宽高（只在还没有对象 key 时；不动 version，不与运营改授权冲突），队列置 DONE。
     *
     * @return 队列行是否仍由本次认领持有（否则什么都不改）
     */
    public boolean completeRehost(
            long assetId,
            int version,
            String s3Key,
            String sha256,
            int width,
            int height,
            Long duplicateOf,
            LocalDateTime now) {
        int n = jdbc.sql("""
                        UPDATE agt_asset_rehost SET status = 'DONE', attempts = attempts + 1, failure = NULL, duplicate_of = ?,
                          version = version + 1, updated_at = ?
                        WHERE asset_id = ? AND version = ? AND status = 'PENDING'""").params(duplicateOf, now, assetId, version).update();
        if (n != 1) {
            return false;
        }
        jdbc.sql("""
                        UPDATE agt_asset SET s3_key = ?, sha256 = ?, width = ?, height = ?, updated_at = ?
                        WHERE id = ? AND s3_key IS NULL""").params(s3Key, sha256, width, height, now, assetId).update();
        return true;
    }

    /** 素材已有对象 key（或已不需要转存）时直接收尾。 */
    public boolean skipRehost(long assetId, int version, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_asset_rehost SET status = 'DONE', version = version + 1, updated_at = ?
                        WHERE asset_id = ? AND version = ? AND status = 'PENDING'""").params(now, assetId, version).update() == 1;
    }

    /** 失败：status 为 PENDING（nextAt 后重试）或 FAILED（不再重试）。 */
    public boolean failRehost(
            long assetId, int version, String status, LocalDateTime nextAt, String failure, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE agt_asset_rehost SET status = ?, attempts = attempts + 1, next_at = ?, failure = ?,
                          version = version + 1, updated_at = ?
                        WHERE asset_id = ? AND version = ? AND status = 'PENDING'""")
                        .params(status, nextAt, failure, now, assetId, version)
                        .update()
                == 1;
    }

    private static RehostRow rehostRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RehostRow(
                rs.getLong("asset_id"),
                rs.getString("status"),
                rs.getInt("attempts"),
                rs.getObject("next_at", LocalDateTime.class),
                rs.getInt("version"));
    }

    public void insertUsage(long id, long assetId, String refType, String refId, String usage, LocalDateTime now) {
        jdbc.sql("""
                        INSERT INTO agt_asset_usage (id, asset_id, ref_type, ref_id, usage_scope, created_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON DUPLICATE KEY UPDATE usage_scope = VALUES(usage_scope)""").params(id, assetId, refType, refId, usage, now).update();
    }

    public int deleteUsages(String refType, String refId) {
        return jdbc.sql("DELETE FROM agt_asset_usage WHERE ref_type = ? AND ref_id = ?")
                .params(refType, refId)
                .update();
    }

    public List<UsageRow> usagesOf(long assetId) {
        return jdbc.sql("""
                        SELECT asset_id, ref_type, ref_id, usage_scope, created_at FROM agt_asset_usage
                        WHERE asset_id = ? ORDER BY created_at, id""")
                .param(assetId)
                .query((rs, n) -> new UsageRow(
                        rs.getLong(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getObject(5, LocalDateTime.class)))
                .list();
    }

    private static AssetRow row(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new AssetRow(
                rs.getLong("id"),
                rs.getString("type"),
                rs.getString("source_url"),
                rs.getString("s3_key"),
                rs.getString("dedup_hash"),
                rs.getString("sha256"),
                (Integer) rs.getObject("width", Integer.class),
                (Integer) rs.getObject("height", Integer.class),
                rs.getString("source"),
                rs.getString("source_ref"),
                rs.getString("license_scope"),
                rs.getString("license_note"),
                rs.getObject("license_expires_at", LocalDateTime.class),
                (Long) rs.getObject("product_id", Long.class),
                rs.getString("status"),
                rs.getInt("usage_count"),
                rs.getInt("version"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("updated_at", LocalDateTime.class),
                rs.getString("rehost_status"),
                (Long) rs.getObject("duplicate_of", Long.class));
    }
}
