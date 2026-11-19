package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.nullableInt;
import static com.yuanyuan.supply.infrastructure.Db.nullableLong;
import static com.yuanyuan.supply.infrastructure.Db.utc;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** supply_supplier、supply_connection、supply_carrier_mapping 的读写。 */
@Repository
public class SupplierRepository {

    private final JdbcClient jdbc;

    public SupplierRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 供应商

    public record SupplierRow(
            long id,
            String code,
            String name,
            String providerCode,
            String fulfillmentModes,
            String paymentMode,
            String defaultShipFrom,
            Long warehouseId,
            int slaDays,
            Long returnAddressId,
            String status,
            int version,
            Instant updatedAt) {}

    private static final String SUPPLIER_COLS = "id, code, name, provider_code, fulfillment_modes, payment_mode,"
            + " default_ship_from, warehouse_id, sla_days, return_address_id, status, version, updated_at";

    private static SupplierRow supplier(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new SupplierRow(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("provider_code"),
                rs.getString("fulfillment_modes"),
                rs.getString("payment_mode"),
                rs.getString("default_ship_from"),
                nullableLong(rs, "warehouse_id"),
                rs.getInt("sla_days"),
                nullableLong(rs, "return_address_id"),
                rs.getString("status"),
                rs.getInt("version"),
                instant(rs, "updated_at"));
    }

    public void insertSupplier(SupplierRow r, long operatorId, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_supplier (id, code, name, provider_code, fulfillment_modes, payment_mode,
                          default_ship_from, warehouse_id, sla_days, return_address_id, status, version, created_by,
                          updated_by, created_at, updated_at)
                        VALUES (:id, :code, :name, :provider, :modes, :pay, :from, :wh, :sla, :ret, :status, 0, :op, :op,
                          :now, :now)""")
                .param("id", r.id())
                .param("code", r.code())
                .param("name", r.name())
                .param("provider", r.providerCode())
                .param("modes", r.fulfillmentModes())
                .param("pay", r.paymentMode())
                .param("from", r.defaultShipFrom())
                .param("wh", r.warehouseId())
                .param("sla", r.slaDays())
                .param("ret", r.returnAddressId())
                .param("status", r.status())
                .param("op", operatorId)
                .param("now", utc(now))
                .update();
    }

    public int updateSupplier(SupplierRow r, int expectedVersion, long operatorId, Instant now) {
        return jdbc.sql("""
                        UPDATE supply_supplier SET name = :name, fulfillment_modes = :modes, payment_mode = :pay,
                          default_ship_from = :from, warehouse_id = :wh, sla_days = :sla, return_address_id = :ret,
                          version = version + 1, updated_by = :op, updated_at = :now
                        WHERE id = :id AND version = :v""")
                .param("name", r.name())
                .param("modes", r.fulfillmentModes())
                .param("pay", r.paymentMode())
                .param("from", r.defaultShipFrom())
                .param("wh", r.warehouseId())
                .param("sla", r.slaDays())
                .param("ret", r.returnAddressId())
                .param("op", operatorId)
                .param("now", utc(now))
                .param("id", r.id())
                .param("v", expectedVersion)
                .update();
    }

    public int updateSupplierStatus(long id, String status, long operatorId, Instant now) {
        return jdbc.sql("UPDATE supply_supplier SET status = ?, version = version + 1, updated_by = ?, updated_at = ?"
                        + " WHERE id = ?")
                .params(status, operatorId, utc(now), id)
                .update();
    }

    public Optional<SupplierRow> findSupplier(long id) {
        return jdbc.sql("SELECT " + SUPPLIER_COLS + " FROM supply_supplier WHERE id = ?")
                .param(id)
                .query(SupplierRepository::supplier)
                .optional();
    }

    public boolean supplierCodeExists(String code) {
        return jdbc.sql("SELECT COUNT(*) FROM supply_supplier WHERE code = ?")
                        .param(code)
                        .query(Long.class)
                        .single()
                > 0;
    }

    public List<SupplierRow> listSuppliers() {
        return jdbc.sql("SELECT " + SUPPLIER_COLS + " FROM supply_supplier ORDER BY code")
                .query(SupplierRepository::supplier)
                .list();
    }

    // ---------------------------------------------------------------- 连接

    public record ConnectionRow(
            long id,
            long supplierId,
            String connectionId,
            String environment,
            String credentialRef,
            String webhookSecretRef,
            String settingsJson,
            Integer qpsLimit,
            Integer dailyBudget,
            String status,
            String healthStatus,
            Instant lastHealthAt,
            String lastError,
            Instant lastErrorAt,
            int version) {}

    private static final String CONNECTION_COLS = "id, supplier_id, connection_id, environment, credential_ref,"
            + " webhook_secret_ref, settings, qps_limit, daily_budget, status, health_status, last_health_at, last_error,"
            + " last_error_at, version";

    private static ConnectionRow connection(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new ConnectionRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getString("connection_id"),
                rs.getString("environment"),
                rs.getString("credential_ref"),
                rs.getString("webhook_secret_ref"),
                rs.getString("settings"),
                nullableInt(rs, "qps_limit"),
                nullableInt(rs, "daily_budget"),
                rs.getString("status"),
                rs.getString("health_status"),
                instant(rs, "last_health_at"),
                rs.getString("last_error"),
                instant(rs, "last_error_at"),
                rs.getInt("version"));
    }

    public void insertConnection(ConnectionRow r, long operatorId, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_connection (id, supplier_id, connection_id, environment, credential_ref,
                          webhook_secret_ref, settings, qps_limit, daily_budget, status, health_status, version,
                          created_by, updated_by, created_at, updated_at)
                        VALUES (:id, :sup, :conn, :env, :cred, :hook, :settings, :qps, :budget, :status, :health, 0,
                          :op, :op, :now, :now)""")
                .param("id", r.id())
                .param("sup", r.supplierId())
                .param("conn", r.connectionId())
                .param("env", r.environment())
                .param("cred", r.credentialRef())
                .param("hook", r.webhookSecretRef())
                .param("settings", r.settingsJson())
                .param("qps", r.qpsLimit())
                .param("budget", r.dailyBudget())
                .param("status", r.status())
                .param("health", r.healthStatus())
                .param("op", operatorId)
                .param("now", utc(now))
                .update();
    }

    public int updateConnectionStatus(long id, String status, long operatorId, Instant now) {
        return jdbc.sql("UPDATE supply_connection SET status = ?, version = version + 1, updated_by = ?,"
                        + " updated_at = ? WHERE id = ?")
                .params(status, operatorId, utc(now), id)
                .update();
    }

    /** 修改展示信息（按版本条件更新，返回影响行数）。 */
    public int updateConnection(
            long id,
            String credentialRef,
            String webhookSecretRef,
            String settingsJson,
            Integer qpsLimit,
            Integer dailyBudget,
            int expectedVersion,
            long operatorId,
            Instant now) {
        return jdbc.sql("""
                        UPDATE supply_connection SET credential_ref = :cred, webhook_secret_ref = :hook, settings = :settings,
                          qps_limit = :qps, daily_budget = :budget, version = version + 1, updated_by = :op, updated_at = :now
                        WHERE id = :id AND version = :version""")
                .param("cred", credentialRef)
                .param("hook", webhookSecretRef)
                .param("settings", settingsJson)
                .param("qps", qpsLimit)
                .param("budget", dailyBudget)
                .param("op", operatorId)
                .param("now", utc(now))
                .param("id", id)
                .param("version", expectedVersion)
                .update();
    }

    /** 已登记的全部连接 id。 */
    public java.util.Set<String> registeredConnectionIds() {
        return new java.util.HashSet<>(jdbc.sql("SELECT connection_id FROM supply_connection")
                .query(String.class)
                .list());
    }

    /** 健康状态与最近错误（错误为空时只更新健康状态与时间）。 */
    public void updateHealth(String connectionId, String health, String error, Instant now) {
        if (error == null) {
            jdbc.sql("UPDATE supply_connection SET health_status = ?, last_health_at = ?, updated_at = ?"
                            + " WHERE connection_id = ?")
                    .params(health, utc(now), utc(now), connectionId)
                    .update();
        } else {
            jdbc.sql("UPDATE supply_connection SET health_status = ?, last_health_at = ?, last_error = ?,"
                            + " last_error_at = ?, updated_at = ? WHERE connection_id = ?")
                    .params(health, utc(now), truncate(error, 255), utc(now), utc(now), connectionId)
                    .update();
        }
    }

    public Optional<ConnectionRow> findConnection(long id) {
        return jdbc.sql("SELECT " + CONNECTION_COLS + " FROM supply_connection WHERE id = ?")
                .param(id)
                .query(SupplierRepository::connection)
                .optional();
    }

    public Optional<ConnectionRow> findConnectionById(String connectionId) {
        return jdbc.sql("SELECT " + CONNECTION_COLS + " FROM supply_connection WHERE connection_id = ?")
                .param(connectionId)
                .query(SupplierRepository::connection)
                .optional();
    }

    public List<ConnectionRow> listConnections(long supplierId) {
        return jdbc.sql("SELECT " + CONNECTION_COLS + " FROM supply_connection WHERE supplier_id = ? ORDER BY id")
                .param(supplierId)
                .query(SupplierRepository::connection)
                .list();
    }

    /** 供应商第一个启用的连接（建采购单时选用）。 */
    public Optional<ConnectionRow> firstActiveConnection(long supplierId) {
        return jdbc.sql("SELECT " + CONNECTION_COLS
                        + " FROM supply_connection WHERE supplier_id = ? AND status = 'ACTIVE' AND health_status <> 'FROZEN'"
                        + " ORDER BY id LIMIT 1")
                .param(supplierId)
                .query(SupplierRepository::connection)
                .optional();
    }

    public List<ConnectionRow> listActiveConnections() {
        return jdbc.sql("SELECT " + CONNECTION_COLS + " FROM supply_connection WHERE status = 'ACTIVE' ORDER BY id")
                .query(SupplierRepository::connection)
                .list();
    }

    // ---------------------------------------------------------------- 承运商映射

    public record CarrierMappingRow(
            long id, long supplierId, String extCarrierName, String carrierCode, boolean active) {}

    /** 新增或按（供应商, 名称）更新；返回行 id。 */
    public long upsertCarrierMapping(
            long id, long supplierId, String name, String carrierCode, boolean active, long operatorId, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_carrier_mapping (id, supplier_id, ext_carrier_name, carrier_code, active, version,
                          created_by, updated_by, created_at, updated_at)
                        VALUES (:id, :sup, :name, :code, :active, 0, :op, :op, :now, :now)
                        ON DUPLICATE KEY UPDATE carrier_code = VALUES(carrier_code), active = VALUES(active),
                          version = version + 1, updated_by = VALUES(updated_by), updated_at = VALUES(updated_at)""")
                .param("id", id)
                .param("sup", supplierId)
                .param("name", name)
                .param("code", carrierCode)
                .param("active", active ? 1 : 0)
                .param("op", operatorId)
                .param("now", utc(now))
                .update();
        return jdbc.sql("SELECT id FROM supply_carrier_mapping WHERE supplier_id = ? AND ext_carrier_name = ?")
                .params(supplierId, name)
                .query(Long.class)
                .single();
    }

    public Optional<String> carrierCodeFor(long supplierId, String normalizedName) {
        return jdbc.sql("SELECT carrier_code FROM supply_carrier_mapping WHERE supplier_id = ? AND ext_carrier_name = ?"
                        + " AND active = 1")
                .params(supplierId, normalizedName)
                .query(String.class)
                .optional();
    }

    public List<CarrierMappingRow> listCarrierMappings(long supplierId) {
        return jdbc.sql("SELECT id, supplier_id, ext_carrier_name, carrier_code, active FROM supply_carrier_mapping"
                        + " WHERE supplier_id = ? ORDER BY ext_carrier_name")
                .param(supplierId)
                .query((rs, i) -> new CarrierMappingRow(
                        rs.getLong("id"),
                        rs.getLong("supplier_id"),
                        rs.getString("ext_carrier_name"),
                        rs.getString("carrier_code"),
                        rs.getInt("active") == 1))
                .list();
    }

    // ---------------------------------------------------------------- 同步游标

    public Optional<Instant> lastSuccess(String connectionId, String job) {
        return jdbc.sql("SELECT last_success_at FROM supply_sync_cursor WHERE connection_id = ? AND job = ?")
                .params(connectionId, job)
                .query((rs, i) -> instant(rs, "last_success_at"))
                .optional()
                .filter(java.util.Objects::nonNull);
    }

    public void markSuccess(long id, long supplierId, String connectionId, String job, String cursor, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_sync_cursor (id, supplier_id, connection_id, job, cursor_value, last_success_at,
                          version, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, 0, ?)
                        ON DUPLICATE KEY UPDATE cursor_value = VALUES(cursor_value), last_success_at = VALUES(last_success_at),
                          version = version + 1, updated_at = VALUES(updated_at)""")
                .params(id, supplierId, connectionId, job, cursor, utc(now), utc(now))
                .update();
    }

    static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
