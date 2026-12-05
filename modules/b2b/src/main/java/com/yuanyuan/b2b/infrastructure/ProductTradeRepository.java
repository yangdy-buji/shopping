package com.yuanyuan.b2b.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_product_trade：产品的内部贸易信息（底价等，b2b-#44）。 */
@Repository
public class ProductTradeRepository {

    private final JdbcClient jdbc;

    public ProductTradeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record TradeRow(
            long productId,
            String sourceKey,
            BigDecimal floorPrice,
            String currency,
            String incoterm,
            Integer moqQty,
            String sourceRef,
            String rawJson,
            int version,
            LocalDateTime updatedAt) {}

    private static final String COLUMNS =
            "product_id, source_key, floor_price, currency, incoterm, moq_qty, source_ref,"
                    + " raw_json, version, updated_at";

    public List<TradeRow> find(Collection<Long> productIds) {
        if (productIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM b2b_product_trade WHERE product_id IN (:ids)")
                .param("ids", productIds)
                .query(ProductTradeRepository::row)
                .list();
    }

    public Optional<TradeRow> findBySourceKey(String sourceKey) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM b2b_product_trade WHERE source_key = ?")
                .param(sourceKey)
                .query(ProductTradeRepository::row)
                .optional();
    }

    public Optional<TradeRow> lock(long productId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM b2b_product_trade WHERE product_id = ? FOR UPDATE")
                .param(productId)
                .query(ProductTradeRepository::row)
                .optional();
    }

    /** 后台改价：新建（已存在撞主键）。 */
    public void insert(
            long productId,
            BigDecimal floorPrice,
            String currency,
            String incoterm,
            Integer moqQty,
            long operatorId,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_product_trade (product_id, floor_price, currency, incoterm, moq_qty, version,"
                        + " updated_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?)")
                .params(productId, floorPrice, currency, incoterm, moqQty, operatorId, now, now)
                .update();
    }

    /** 后台改价：乐观锁，影响 0 行即冲突。 */
    public int update(
            long productId,
            int version,
            BigDecimal floorPrice,
            String currency,
            String incoterm,
            Integer moqQty,
            long operatorId,
            LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_product_trade SET floor_price = ?, currency = ?, incoterm = ?, moq_qty = ?,"
                        + " updated_by = ?, version = version + 1, updated_at = ? WHERE product_id = ? AND version = ?")
                .params(floorPrice, currency, incoterm, moqQty, operatorId, now, productId, version)
                .update();
    }

    /** 导入写一整条：不存在就建，存在就整条覆盖并升版本。 */
    public void upsertImported(
            long productId,
            String sourceKey,
            BigDecimal floorPrice,
            String currency,
            String incoterm,
            Integer moqQty,
            String sourceRef,
            String rawJson,
            long operatorId,
            LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_product_trade (product_id, source_key, floor_price, currency, incoterm, moq_qty,"
                        + " source_ref, raw_json, version, updated_by, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE source_key = VALUES(source_key), floor_price = VALUES(floor_price),"
                        + " currency = VALUES(currency), incoterm = VALUES(incoterm), moq_qty = VALUES(moq_qty),"
                        + " source_ref = VALUES(source_ref), raw_json = VALUES(raw_json), version = version + 1,"
                        + " updated_by = VALUES(updated_by), updated_at = VALUES(updated_at)")
                .params(
                        productId,
                        sourceKey,
                        floorPrice,
                        currency,
                        incoterm,
                        moqQty,
                        sourceRef,
                        rawJson,
                        operatorId,
                        now,
                        now)
                .update();
    }

    /** 展示商品 → 其关联产品在该币种下的底价（没有底价的产品不列）。 */
    public Map<Long, List<BigDecimal>> floorsByListing(Collection<Long> listingIds, String currency) {
        Map<Long, List<BigDecimal>> out = new HashMap<>();
        if (listingIds.isEmpty()) {
            return out;
        }
        jdbc.sql("SELECT lp.listing_id, t.floor_price FROM b2b_listing_product lp"
                        + " JOIN b2b_product_trade t ON t.product_id = lp.product_id"
                        + " WHERE lp.listing_id IN (:ids) AND t.floor_price IS NOT NULL AND t.currency = :currency")
                .param("ids", listingIds)
                .param("currency", currency)
                .query((rs, n) -> Map.entry(rs.getLong(1), rs.getBigDecimal(2)))
                .list()
                .forEach(e ->
                        out.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(e.getValue()));
        return out;
    }

    private static TradeRow row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        int moq = rs.getInt("moq_qty");
        return new TradeRow(
                rs.getLong("product_id"),
                rs.getString("source_key"),
                rs.getBigDecimal("floor_price"),
                rs.getString("currency"),
                rs.getString("incoterm"),
                rs.wasNull() ? null : moq,
                rs.getString("source_ref"),
                rs.getString("raw_json"),
                rs.getInt("version"),
                rs.getTimestamp("updated_at").toLocalDateTime());
    }
}
