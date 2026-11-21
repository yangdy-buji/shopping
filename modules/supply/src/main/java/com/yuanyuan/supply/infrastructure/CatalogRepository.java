package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.nullableInt;
import static com.yuanyuan.supply.infrastructure.Db.utc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 货源商品、变体、成本历史、按仓库存与绑定（supply_source_*、supply_cost_history、supply_sku_binding）。 */
@Repository
public class CatalogRepository {

    private final JdbcClient jdbc;

    public CatalogRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 货源商品

    public record ProductRow(
            long id,
            long supplierId,
            String extProductId,
            String title,
            String extCategoryId,
            String status,
            String attributesJson,
            String curationStatus,
            String curationNote,
            Instant lastSyncedAt,
            int version) {}

    private static final String PRODUCT_COLS = "id, supplier_id, ext_product_id, title, ext_category_id, status,"
            + " attributes, curation_status, curation_note, last_synced_at, version";

    private static ProductRow product(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new ProductRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getString("ext_product_id"),
                rs.getString("title"),
                rs.getString("ext_category_id"),
                rs.getString("status"),
                rs.getString("attributes"),
                rs.getString("curation_status"),
                rs.getString("curation_note"),
                instant(rs, "last_synced_at"),
                rs.getInt("version"));
    }

    public Optional<ProductRow> findProduct(long id) {
        return jdbc.sql("SELECT " + PRODUCT_COLS + " FROM supply_source_product WHERE id = ?")
                .param(id)
                .query(CatalogRepository::product)
                .optional();
    }

    public Optional<ProductRow> findProduct(long supplierId, String extProductId) {
        return jdbc.sql("SELECT " + PRODUCT_COLS
                        + " FROM supply_source_product WHERE supplier_id = ? AND ext_product_id = ?")
                .params(supplierId, extProductId)
                .query(CatalogRepository::product)
                .optional();
    }

    public List<ProductRow> listProducts(Long supplierId, String curationStatus, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + PRODUCT_COLS + " FROM supply_source_product WHERE 1 = 1");
        if (supplierId != null) {
            sql.append(" AND supplier_id = :sup");
        }
        if (curationStatus != null) {
            sql.append(" AND curation_status = :cur");
        }
        sql.append(" ORDER BY updated_at DESC, id DESC LIMIT :limit");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("limit", limit);
        if (supplierId != null) {
            spec = spec.param("sup", supplierId);
        }
        if (curationStatus != null) {
            spec = spec.param("cur", curationStatus);
        }
        return spec.query(CatalogRepository::product).list();
    }

    public void insertProduct(ProductRow r, long operatorId, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_source_product (id, supplier_id, ext_product_id, title, ext_category_id, status,
                          attributes, curation_status, last_synced_at, version, created_by, updated_by, created_at, updated_at)
                        VALUES (:id, :sup, :ext, :title, :cat, :status, :attrs, :cur, :now, 0, :op, :op, :now, :now)""")
                .param("id", r.id())
                .param("sup", r.supplierId())
                .param("ext", r.extProductId())
                .param("title", r.title())
                .param("cat", r.extCategoryId())
                .param("status", r.status())
                .param("attrs", r.attributesJson())
                .param("cur", r.curationStatus())
                .param("op", operatorId)
                .param("now", utc(now))
                .update();
    }

    public void updateProductContent(
            long id, String title, String extCategoryId, String attrs, long operatorId, Instant now) {
        jdbc.sql("UPDATE supply_source_product SET title = ?, ext_category_id = ?, attributes = ?, status = 'ACTIVE',"
                        + " last_synced_at = ?, version = version + 1, updated_by = ?, updated_at = ? WHERE id = ?")
                .params(title, extCategoryId, attrs, utc(now), operatorId, utc(now), id)
                .update();
    }

    /** 选品状态条件更新：只有 from 状态时才改。 */
    public int updateCuration(long id, String from, String to, String note, long operatorId, Instant now) {
        return jdbc.sql(
                        "UPDATE supply_source_product SET curation_status = ?, curation_note = ?, version = version + 1,"
                                + " updated_by = ?, updated_at = ? WHERE id = ? AND curation_status = ?")
                .params(to, note, operatorId, utc(now), id, from)
                .update();
    }

    public void markProductDelisted(long id, Instant now) {
        jdbc.sql(
                        "UPDATE supply_source_product SET status = 'DELISTED', version = version + 1, updated_at = ? WHERE id = ?")
                .params(utc(now), id)
                .update();
    }

    // ---------------------------------------------------------------- 货源变体

    public record VariantRow(
            long id,
            long supplierId,
            long sourceProductId,
            String extVariantId,
            String extSku,
            String optionsJson,
            Integer weightG,
            String dimsMm,
            String hsCode,
            BigDecimal costAmount,
            String costCurrency,
            String status,
            Instant costUpdatedAt,
            int version) {}

    private static final String VARIANT_COLS = "id, supplier_id, source_product_id, ext_variant_id, ext_sku, options,"
            + " weight_g, dims_mm, hs_code, cost_amount, cost_currency, status, cost_updated_at, version";

    private static VariantRow variant(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new VariantRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getLong("source_product_id"),
                rs.getString("ext_variant_id"),
                rs.getString("ext_sku"),
                rs.getString("options"),
                nullableInt(rs, "weight_g"),
                rs.getString("dims_mm"),
                rs.getString("hs_code"),
                rs.getBigDecimal("cost_amount"),
                rs.getString("cost_currency"),
                rs.getString("status"),
                instant(rs, "cost_updated_at"),
                rs.getInt("version"));
    }

    public Optional<VariantRow> findVariant(long id) {
        return jdbc.sql("SELECT " + VARIANT_COLS + " FROM supply_source_variant WHERE id = ?")
                .param(id)
                .query(CatalogRepository::variant)
                .optional();
    }

    public Optional<VariantRow> findVariant(long supplierId, String extVariantId) {
        return jdbc.sql("SELECT " + VARIANT_COLS
                        + " FROM supply_source_variant WHERE supplier_id = ? AND ext_variant_id = ?")
                .params(supplierId, extVariantId)
                .query(CatalogRepository::variant)
                .optional();
    }

    public List<VariantRow> variantsOf(long sourceProductId) {
        return jdbc.sql("SELECT " + VARIANT_COLS
                        + " FROM supply_source_variant WHERE source_product_id = ? ORDER BY id")
                .param(sourceProductId)
                .query(CatalogRepository::variant)
                .list();
    }

    public void insertVariant(VariantRow r, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_source_variant (id, supplier_id, source_product_id, ext_variant_id, ext_sku, options,
                          weight_g, dims_mm, hs_code, cost_amount, cost_currency, status, cost_updated_at, version, created_at,
                          updated_at)
                        VALUES (:id, :sup, :prod, :ext, :sku, :opts, :w, :dims, :hs, :cost, :cur, 'ACTIVE', :now, 0, :now, :now)""")
                .param("id", r.id())
                .param("sup", r.supplierId())
                .param("prod", r.sourceProductId())
                .param("ext", r.extVariantId())
                .param("sku", r.extSku())
                .param("opts", r.optionsJson())
                .param("w", r.weightG())
                .param("dims", r.dimsMm())
                .param("hs", r.hsCode())
                .param("cost", r.costAmount())
                .param("cur", r.costCurrency())
                .param("now", utc(now))
                .update();
    }

    public void updateVariantAttributes(VariantRow r, Instant now) {
        jdbc.sql("UPDATE supply_source_variant SET ext_sku = ?, options = ?, weight_g = ?, dims_mm = ?, hs_code = ?,"
                        + " status = 'ACTIVE', version = version + 1, updated_at = ? WHERE id = ?")
                .params(r.extSku(), r.optionsJson(), r.weightG(), r.dimsMm(), r.hsCode(), utc(now), r.id())
                .update();
    }

    /** 成本更新（observedAt 不早于已采纳的才更新）；返回是否更新。 */
    public boolean updateVariantCost(long id, BigDecimal amount, String currency, Instant observedAt, Instant now) {
        return jdbc.sql("UPDATE supply_source_variant SET cost_amount = ?, cost_currency = ?, cost_updated_at = ?,"
                                + " version = version + 1, updated_at = ?"
                                + " WHERE id = ? AND (cost_updated_at IS NULL OR cost_updated_at <= ?)")
                        .params(amount, currency, utc(observedAt), utc(now), id, utc(observedAt))
                        .update()
                > 0;
    }

    public void markVariantsDelisted(Collection<Long> ids, Instant now) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.sql("UPDATE supply_source_variant SET status = 'DELISTED', version = version + 1, updated_at = :now"
                        + " WHERE id IN (:ids)")
                .param("now", utc(now))
                .param("ids", ids)
                .update();
    }

    public void insertCostHistory(
            long id,
            long supplierId,
            long variantId,
            BigDecimal oldAmount,
            BigDecimal newAmount,
            String currency,
            BigDecimal ratio,
            String source,
            String refKey,
            Instant observedAt,
            Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_cost_history (id, supplier_id, source_variant_id, old_amount, new_amount, currency,
                          change_ratio, source, ref_key, observed_at, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(
                        id,
                        supplierId,
                        variantId,
                        oldAmount,
                        newAmount,
                        currency,
                        ratio,
                        source,
                        refKey,
                        utc(observedAt),
                        utc(now))
                .update();
    }

    // ---------------------------------------------------------------- 按仓库存

    /** 写最新库存（observedAt 不早于已有的才覆盖）；返回是否写入。 */
    public boolean upsertSourceStock(
            long id,
            long supplierId,
            long variantId,
            String warehouseCode,
            String country,
            long available,
            Instant observedAt,
            Instant now) {
        int n = jdbc.sql("""
                        INSERT INTO supply_source_stock (id, supplier_id, source_variant_id, warehouse_code, country,
                          available, verified, observed_at, version, updated_at)
                        VALUES (:id, :sup, :var, :wh, :country, :avail, 1, :obs, 0, :now)
                        ON DUPLICATE KEY UPDATE
                          available = IF(VALUES(observed_at) >= observed_at, VALUES(available), available),
                          country = IF(VALUES(observed_at) >= observed_at, VALUES(country), country),
                          version = IF(VALUES(observed_at) >= observed_at, version + 1, version),
                          updated_at = IF(VALUES(observed_at) >= observed_at, VALUES(updated_at), updated_at),
                          observed_at = GREATEST(observed_at, VALUES(observed_at))""")
                .param("id", id)
                .param("sup", supplierId)
                .param("var", variantId)
                .param("wh", warehouseCode)
                .param("country", country)
                .param("avail", available)
                .param("obs", utc(observedAt))
                .param("now", utc(now))
                .update();
        return n > 0;
    }

    /** 某变体有没有库存数据（供应商报过或运营录过）。 */
    public boolean hasStock(long variantId) {
        return jdbc.sql("SELECT COUNT(*) FROM supply_source_stock WHERE source_variant_id = ?")
                        .param(variantId)
                        .query(Long.class)
                        .single()
                > 0;
    }

    /** 供应商类目的禁售标记；没有映射为空。 */
    public Optional<Boolean> categoryBlocked(long supplierId, String extCategoryId) {
        if (extCategoryId == null || extCategoryId.isBlank()) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT blocked FROM supply_category_mapping WHERE supplier_id = ? AND ext_category_id = ?")
                .params(supplierId, extCategoryId)
                .query((rs, i) -> rs.getInt("blocked") == 1)
                .optional();
    }

    /** 某变体各仓库存合计。 */
    public long totalAvailable(long variantId) {
        return jdbc.sql("SELECT COALESCE(SUM(available), 0) FROM supply_source_stock WHERE source_variant_id = ?")
                .param(variantId)
                .query(Long.class)
                .single();
    }

    // ---------------------------------------------------------------- 绑定

    public record BindingRow(
            long id,
            long supplierId,
            long offerId,
            long productId,
            long sourceVariantId,
            int packQty,
            int priority,
            long warehouseId,
            BigDecimal stockCap,
            boolean active,
            int version) {}

    private static final String BINDING_COLS = "id, supplier_id, offer_id, product_id, source_variant_id, pack_qty,"
            + " priority, warehouse_id, stock_cap, active, version";

    private static BindingRow binding(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new BindingRow(
                rs.getLong("id"),
                rs.getLong("supplier_id"),
                rs.getLong("offer_id"),
                rs.getLong("product_id"),
                rs.getLong("source_variant_id"),
                rs.getInt("pack_qty"),
                rs.getInt("priority"),
                rs.getLong("warehouse_id"),
                rs.getBigDecimal("stock_cap"),
                rs.getInt("active") == 1,
                rs.getInt("version"));
    }

    /** 新增或按（offer, 供应商, 变体）更新并启用；返回行 id。 */
    public long upsertBinding(BindingRow r, long operatorId, Instant now) {
        jdbc.sql("""
                        INSERT INTO supply_sku_binding (id, supplier_id, offer_id, product_id, source_variant_id, pack_qty,
                          priority, warehouse_id, stock_cap, active, version, created_by, updated_by, created_at, updated_at)
                        VALUES (:id, :sup, :offer, :product, :var, :pack, :prio, :wh, :cap, 1, 0, :op, :op, :now, :now)
                        ON DUPLICATE KEY UPDATE product_id = VALUES(product_id), pack_qty = VALUES(pack_qty),
                          priority = VALUES(priority), warehouse_id = VALUES(warehouse_id), stock_cap = VALUES(stock_cap),
                          active = 1, hold_reason = NULL, held_at = NULL, version = version + 1,
                          updated_by = VALUES(updated_by), updated_at = VALUES(updated_at)""")
                .param("id", r.id())
                .param("sup", r.supplierId())
                .param("offer", r.offerId())
                .param("product", r.productId())
                .param("var", r.sourceVariantId())
                .param("pack", r.packQty())
                .param("prio", r.priority())
                .param("wh", r.warehouseId())
                .param("cap", r.stockCap())
                .param("op", operatorId)
                .param("now", utc(now))
                .update();
        return jdbc.sql(
                        "SELECT id FROM supply_sku_binding WHERE offer_id = ? AND supplier_id = ? AND source_variant_id = ?")
                .params(r.offerId(), r.supplierId(), r.sourceVariantId())
                .query(Long.class)
                .single();
    }

    public int deactivateBinding(long id, long operatorId, Instant now) {
        return jdbc.sql(
                        "UPDATE supply_sku_binding SET active = 0, version = version + 1, updated_by = ?, updated_at = ?"
                                + " WHERE id = ?")
                .params(operatorId, utc(now), id)
                .update();
    }

    public Optional<BindingRow> findBinding(long id) {
        return jdbc.sql("SELECT " + BINDING_COLS + " FROM supply_sku_binding WHERE id = ?")
                .param(id)
                .query(CatalogRepository::binding)
                .optional();
    }

    public List<BindingRow> bindingsOfOffer(long offerId) {
        return jdbc.sql("SELECT " + BINDING_COLS + " FROM supply_sku_binding WHERE offer_id = ? ORDER BY priority, id")
                .param(offerId)
                .query(CatalogRepository::binding)
                .list();
    }

    /** 绑定列表（后台）：供应商可空，最近更新的在前。 */
    public List<BindingRow> listBindings(Long supplierId, boolean activeOnly, int limit) {
        return jdbc.sql("SELECT " + BINDING_COLS + " FROM supply_sku_binding WHERE (:sup IS NULL OR supplier_id = :sup)"
                        + " AND (:active = 0 OR active = 1) ORDER BY updated_at DESC, id DESC LIMIT :limit")
                .param("sup", supplierId)
                .param("active", activeOnly ? 1 : 0)
                .param("limit", limit)
                .query(CatalogRepository::binding)
                .list();
    }

    public List<BindingRow> activeBindingsOfVariant(long variantId) {
        return jdbc.sql("SELECT " + BINDING_COLS + " FROM supply_sku_binding WHERE source_variant_id = ? AND active = 1"
                        + " ORDER BY id")
                .param(variantId)
                .query(CatalogRepository::binding)
                .list();
    }

    // ---------------------------------------------------------------- 货源暂停（平台 SPI S10，platform-spi #317）

    /** 暂停变体的启用绑定（已暂停的不动）。@return 本次新暂停的绑定 */
    public List<BindingRow> holdBindingsOfVariant(long variantId, String reason, Instant now) {
        List<BindingRow> targets = jdbc.sql("SELECT " + BINDING_COLS + " FROM supply_sku_binding"
                        + " WHERE source_variant_id = ? AND active = 1 AND hold_reason IS NULL ORDER BY id FOR UPDATE")
                .param(variantId)
                .query(CatalogRepository::binding)
                .list();
        for (BindingRow b : targets) {
            jdbc.sql("UPDATE supply_sku_binding SET hold_reason = ?, held_at = ?, version = version + 1, updated_at = ?"
                            + " WHERE id = ? AND hold_reason IS NULL")
                    .params(reason, utc(now), utc(now), b.id())
                    .update();
        }
        return targets;
    }

    /** 解除变体绑定的暂停。@return 被解除的绑定（解除前的行） */
    public List<BindingRow> releaseBindingsOfVariant(long variantId, Instant now) {
        List<BindingRow> targets = jdbc.sql("SELECT " + BINDING_COLS + " FROM supply_sku_binding"
                        + " WHERE source_variant_id = ? AND hold_reason IS NOT NULL ORDER BY id FOR UPDATE")
                .param(variantId)
                .query(CatalogRepository::binding)
                .list();
        for (BindingRow b : targets) {
            jdbc.sql("UPDATE supply_sku_binding SET hold_reason = NULL, held_at = NULL, version = version + 1,"
                            + " updated_at = ? WHERE id = ?")
                    .params(utc(now), b.id())
                    .update();
        }
        return targets;
    }

    /** 已暂停的绑定 id（库存同步跳过它们）。 */
    public java.util.Set<Long> heldBindingIds(Collection<Long> bindingIds) {
        if (bindingIds.isEmpty()) {
            return java.util.Set.of();
        }
        return new java.util.HashSet<>(
                jdbc.sql("SELECT id FROM supply_sku_binding WHERE id IN (:ids) AND hold_reason IS NOT NULL")
                        .param("ids", bindingIds)
                        .query(Long.class)
                        .list());
    }

    /** 同一 offer、同一虚拟仓里仍可用的绑定（启用、未暂停、变体在售），按 priority、id。 */
    public List<BindingRow> usableBindingsOf(long offerId, long warehouseId) {
        return jdbc.sql(
                        "SELECT b.id, b.supplier_id, b.offer_id, b.product_id, b.source_variant_id, b.pack_qty, b.priority,"
                                + " b.warehouse_id, b.stock_cap, b.active, b.version"
                                + " FROM supply_sku_binding b JOIN supply_source_variant v ON v.id = b.source_variant_id"
                                + " WHERE b.offer_id = ? AND b.warehouse_id = ? AND b.active = 1 AND b.hold_reason IS NULL"
                                + " AND v.status = 'ACTIVE' ORDER BY b.priority, b.id")
                .params(offerId, warehouseId)
                .query(CatalogRepository::binding)
                .list();
    }

    /** 变体各仓库存最近的观测时间（清零或重算时观测时间不早于它，免得库存模块按旧报文丢弃）。 */
    public Optional<Instant> latestStockObservedAt(Collection<Long> variantIds) {
        if (variantIds.isEmpty()) {
            return Optional.empty();
        }
        return jdbc
                .sql("SELECT MAX(observed_at) AS latest FROM supply_source_stock WHERE source_variant_id IN (:ids)")
                .param("ids", variantIds)
                .query((rs, i) -> Optional.ofNullable(instant(rs, "latest")))
                .list()
                .stream()
                .flatMap(Optional::stream)
                .findFirst();
    }

    /** 某供应商启用的绑定及其变体外部 id（库存拉取用）。 */
    public record BoundVariant(BindingRow binding, String extVariantId) {}

    public List<BoundVariant> activeBindingsOfSupplier(long supplierId) {
        return jdbc.sql(
                        "SELECT b.id, b.supplier_id, b.offer_id, b.product_id, b.source_variant_id, b.pack_qty, b.priority,"
                                + " b.warehouse_id, b.stock_cap, b.active, b.version, v.ext_variant_id"
                                + " FROM supply_sku_binding b JOIN supply_source_variant v ON v.id = b.source_variant_id"
                                + " WHERE b.supplier_id = ? AND b.active = 1 AND v.status = 'ACTIVE' ORDER BY b.id")
                .param(supplierId)
                .query((rs, i) -> new BoundVariant(binding(rs, i), rs.getString("ext_variant_id")))
                .list();
    }

    public boolean productExists(long supplierId, String extProductId) {
        return jdbc.sql("SELECT COUNT(*) FROM supply_source_product WHERE supplier_id = ? AND ext_product_id = ?")
                        .params(supplierId, extProductId)
                        .query(Long.class)
                        .single()
                > 0;
    }

    /** 路由候选：这些 offer 的启用绑定，连同变体成本、变体与供应商是否可用。 */
    public record CandidateRow(
            long bindingId,
            long supplierId,
            long offerId,
            long sourceVariantId,
            String extVariantId,
            int packQty,
            int priority,
            long warehouseId,
            boolean usable,
            BigDecimal costAmount) {}

    public List<CandidateRow> candidates(Collection<Long> offerIds) {
        if (offerIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT b.id, b.supplier_id, b.offer_id, b.source_variant_id, v.ext_variant_id, b.pack_qty, b.priority,
                          b.warehouse_id, v.cost_amount,
                          (v.status = 'ACTIVE' AND s.status = 'ACTIVE') AS usable
                        FROM supply_sku_binding b
                          JOIN supply_source_variant v ON v.id = b.source_variant_id
                          JOIN supply_supplier s ON s.id = b.supplier_id
                        WHERE b.active = 1 AND b.offer_id IN (:offers)""")
                .param("offers", offerIds)
                .query((rs, i) -> new CandidateRow(
                        rs.getLong("id"),
                        rs.getLong("supplier_id"),
                        rs.getLong("offer_id"),
                        rs.getLong("source_variant_id"),
                        rs.getString("ext_variant_id"),
                        rs.getInt("pack_qty"),
                        rs.getInt("priority"),
                        rs.getLong("warehouse_id"),
                        rs.getBoolean("usable"),
                        rs.getBigDecimal("cost_amount")))
                .list();
    }
}
