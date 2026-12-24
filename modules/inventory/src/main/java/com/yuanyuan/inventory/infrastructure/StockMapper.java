package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 库存行。数量变更只走 {@link #applyDelta}：条件更新（各数量变更后不为负 + version），影响 0 行即冲突或不足
 * （库存与仓储“防超卖与一致性”）。调用前先用 {@link #lockRow} 按 (offer_id, warehouse_id) 升序加行锁，避免死锁。
 */
@Mapper
public interface StockMapper extends BaseMapper<StockRow> {

    @Select("SELECT * FROM stock WHERE offer_id = #{offerId} AND warehouse_id = #{warehouseId} FOR UPDATE")
    StockRow lockRow(@Param("offerId") long offerId, @Param("warehouseId") long warehouseId);

    @Update("""
            UPDATE stock SET available = available + #{dA}, locked = locked + #{dL}, committed = committed + #{dC},
            defective = defective + #{dD}, in_stock = #{inStock}, version = version + 1, updated_at = #{now}
            WHERE id = #{id} AND version = #{version}
            AND available + #{dA} >= 0 AND locked + #{dL} >= 0 AND committed + #{dC} >= 0 AND defective + #{dD} >= 0
            """)
    int applyDelta(
            @Param("id") long id,
            @Param("version") int version,
            @Param("dA") BigDecimal dA,
            @Param("dL") BigDecimal dL,
            @Param("dC") BigDecimal dC,
            @Param("dD") BigDecimal dD,
            @Param("inStock") boolean inStock,
            @Param("now") LocalDateTime now);

    @Update("""
            UPDATE stock SET safety_stock = #{safety}, low_stock_threshold = #{threshold}, in_stock = #{inStock},
            version = version + 1, updated_at = #{now} WHERE id = #{id} AND version = #{version}
            """)
    int updateSafety(
            @Param("id") long id,
            @Param("version") int version,
            @Param("safety") BigDecimal safety,
            @Param("threshold") BigDecimal threshold,
            @Param("inStock") boolean inStock,
            @Param("now") LocalDateTime now);

    /** 建 0 库存行，按 (offer_id, warehouse_id) 幂等。 */
    @Insert("""
            INSERT INTO stock (id, seller_id, offer_id, product_id, warehouse_id, available, locked, committed, defective,
            safety_stock, in_stock, version, created_at, updated_at) VALUES (#{id}, #{sellerId}, #{offerId}, #{productId},
            #{warehouseId}, 0, 0, 0, 0, 0, 0, 0, #{now}, #{now}) ON DUPLICATE KEY UPDATE id = id
            """)
    int insertZeroIfAbsent(
            @Param("id") long id,
            @Param("sellerId") long sellerId,
            @Param("offerId") long offerId,
            @Param("productId") long productId,
            @Param("warehouseId") long warehouseId,
            @Param("now") LocalDateTime now);

    /** 同一 offer 其他启用仓是否仍有货（判断 offer 级“有货 ⇄ 无货”切换；与 batchGetStock 同口径，只算 ACTIVE 仓）。 */
    @Select("""
            SELECT COUNT(*) FROM stock s JOIN warehouse w ON w.id = s.warehouse_id WHERE s.offer_id = #{offerId}
            AND s.id <> #{exceptId} AND s.in_stock = 1 AND w.status = 'ACTIVE'
            """)
    long countOtherInStock(@Param("offerId") long offerId, @Param("exceptId") long exceptId);

    @Select("SELECT COUNT(*) FROM warehouse WHERE id = #{warehouseId} AND status = 'ACTIVE'")
    long warehouseActive(@Param("warehouseId") long warehouseId);

    /** 某仓内可分配口径有货的行（仓库启停用时重算 offer 级有货）。 */
    @Select("SELECT * FROM stock WHERE warehouse_id = #{warehouseId} AND in_stock = 1 ORDER BY offer_id")
    List<StockRow> inStockRowsOf(@Param("warehouseId") long warehouseId);

    @Select({
        "<script>SELECT offer_id, SUM(locked) AS locked, SUM(available) AS available FROM stock WHERE offer_id IN",
        "<foreach collection='offerIds' item='o' open='(' separator=',' close=')'>#{o}</foreach>",
        "GROUP BY offer_id</script>"
    })
    List<OfferTotals> totalsByOffer(@Param("offerIds") List<Long> offerIds);

    /**
     * 全仓在手数量（available + locked + committed），用于移动加权成本。不含供应商虚拟仓（SUPPLIER）：虚拟仓不记库存价值（供应链 S1，
     * 评审页 B6），它的数量不参与均价重算与首次定价的补记。
     */
    @Select("""
            SELECT COALESCE(SUM(s.available + s.locked + s.committed), 0) FROM stock s
            JOIN warehouse w ON w.id = s.warehouse_id WHERE s.offer_id = #{offerId} AND w.type <> 'SUPPLIER'
            """)
    BigDecimal onHand(@Param("offerId") long offerId);

    /** 供应商虚拟仓同步：记下报告数与观测时间（调用方已持有行锁；不动数量与 version，数量只经 {@link #applyDelta}）。 */
    @Update("UPDATE stock SET ext_available = #{reported}, ext_synced_at = #{observedAt} WHERE id = #{id}")
    int updateSupplierSync(
            @Param("id") long id,
            @Param("reported") BigDecimal reported,
            @Param("observedAt") LocalDateTime observedAt);

    /** 商品已删除：该 offer 的库存行不再出现在后台列表与预警（数量与 version 不动，变更 iteration-5 #1054）。 */
    @Update("UPDATE stock SET offer_deleted = 1 WHERE offer_id = #{offerId}")
    int markOfferDeleted(@Param("offerId") long offerId);

    class OfferTotals {
        public Long offerId;
        public BigDecimal locked;
        public BigDecimal available;
    }
}
