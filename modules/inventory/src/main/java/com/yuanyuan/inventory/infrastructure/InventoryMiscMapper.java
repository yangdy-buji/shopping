package com.yuanyuan.inventory.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 非雪花主键的小表：预占墓碑、选仓设置、选仓日志、商品成本。 */
@Mapper
public interface InventoryMiscMapper {

    @Select("SELECT COUNT(*) FROM stock_lock_tombstone WHERE parent_order_no = #{no} AND expires_at > #{now}")
    long activeTombstone(@Param("no") String parentOrderNo, @Param("now") LocalDateTime now);

    /** 写墓碑；已存在时刷新原因与过期时间。 */
    @Insert("""
            INSERT INTO stock_lock_tombstone (parent_order_no, reason, created_at, expires_at)
            VALUES (#{no}, #{reason}, #{now}, #{expiresAt})
            ON DUPLICATE KEY UPDATE expires_at = GREATEST(expires_at, VALUES(expires_at))
            """)
    int upsertTombstone(
            @Param("no") String parentOrderNo,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now,
            @Param("expiresAt") LocalDateTime expiresAt);

    @Delete("DELETE FROM stock_lock_tombstone WHERE expires_at <= #{now} LIMIT 1000")
    int purgeTombstones(@Param("now") LocalDateTime now);

    @Select("SELECT default_low_stock_threshold FROM sourcing_setting WHERE seller_id = #{sellerId}")
    BigDecimal defaultLowStockThreshold(@Param("sellerId") long sellerId);

    @Select("SELECT result FROM sourcing_log WHERE biz_no = #{bizNo} ORDER BY created_at DESC LIMIT 1")
    String lastSourcingResult(@Param("bizNo") String bizNo);

    /** 当前移动加权成本（出库、补发、残次处置的流水记 unit_cost）；没有成本记录返回 null。 */
    @Select("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = #{offerId}")
    BigDecimal avgCost(@Param("offerId") long offerId);

    /**
     * 出库与补发流水的 unit_cost：同 {@link #avgCost}，但从供应商虚拟仓发出的返回 null（虚拟仓不记库存价值，供应链 S1、评审页 B6；
     * 结算不据此确认 COGS，直发成本取采购单实际成本，见计划 S7）。
     */
    @Select("""
            SELECT c.avg_unit_cost FROM offer_cost c JOIN warehouse w ON w.id = #{warehouseId}
            WHERE c.offer_id = #{offerId} AND w.type <> 'SUPPLIER'
            """)
    BigDecimal issueCost(@Param("offerId") long offerId, @Param("warehouseId") long warehouseId);

    /** 仓库类型（warehouse.type）；仓库不存在为 null。 */
    @Select("SELECT type FROM warehouse WHERE id = #{warehouseId}")
    String warehouseType(@Param("warehouseId") long warehouseId);

    /**
     * 直发采购货款单价（SupplierCostIncurred，平台 SPI S11）：同一发货单的订单行只留最近一次受理的采购单（换源后覆盖），先到后到按 occurred_at 定。
     * occurred_at 须最后赋值（前面的列都拿它比较）。
     */
    @Insert("""
            INSERT INTO dropship_item_cost (id, delivery_no, item_id, order_no, offer_id, po_no, quantity, unit_cost, currency,
              occurred_at, created_at, updated_at)
            VALUES (#{id}, #{deliveryNo}, #{itemId}, #{orderNo}, #{offerId}, #{poNo}, #{quantity}, #{unitCost}, #{currency},
              #{at}, #{now}, #{now})
            ON DUPLICATE KEY UPDATE
              po_no = IF(VALUES(occurred_at) >= occurred_at, VALUES(po_no), po_no),
              quantity = IF(VALUES(occurred_at) >= occurred_at, VALUES(quantity), quantity),
              unit_cost = IF(VALUES(occurred_at) >= occurred_at, VALUES(unit_cost), unit_cost),
              currency = IF(VALUES(occurred_at) >= occurred_at, VALUES(currency), currency),
              updated_at = VALUES(updated_at),
              occurred_at = GREATEST(occurred_at, VALUES(occurred_at))
            """)
    int upsertDropshipCost(
            @Param("id") long id,
            @Param("deliveryNo") String deliveryNo,
            @Param("itemId") long itemId,
            @Param("orderNo") String orderNo,
            @Param("offerId") long offerId,
            @Param("poNo") String poNo,
            @Param("quantity") BigDecimal quantity,
            @Param("unitCost") BigDecimal unitCost,
            @Param("currency") String currency,
            @Param("at") LocalDateTime at,
            @Param("now") LocalDateTime now);

    /** 订单行的直发采购货款单价（各发货单按件数加权，4 位小数）；不是直发或没有记录为 null。 */
    @Select("""
            SELECT ROUND(SUM(quantity * unit_cost) / SUM(quantity), 4) FROM dropship_item_cost
            WHERE order_no = #{orderNo} AND item_id = #{itemId}
            """)
    BigDecimal dropshipUnitCost(@Param("orderNo") String orderNo, @Param("itemId") long itemId);

    /** 成本币种（offer_cost.currency）；没有成本记录返回 null（调用方按站点币种）。 */
    @Select("SELECT currency FROM offer_cost WHERE offer_id = #{offerId}")
    String costCurrency(@Param("offerId") long offerId);

    /** 批量读移动加权成本（offer_id、avg_unit_cost、currency）。 */
    @Select("""
            <script>
            SELECT offer_id AS offerId, avg_unit_cost AS avgUnitCost, currency FROM offer_cost WHERE offer_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    java.util.List<java.util.Map<String, Object>> avgCosts(@Param("ids") java.util.List<Long> offerIds);

    @Select("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = #{offerId} FOR UPDATE")
    BigDecimal lockAvgCost(@Param("offerId") long offerId);

    /**
     * 首次入库建成本行（币种由调用方传站点币种，不依赖列缺省值 USD）；已存在时不变并返回 0。不能先对不存在的行做 SELECT … FOR UPDATE 再 INSERT：
     * 那样会拿间隙锁，两个不同 offer 的首次入库并发时互相等待插入意向锁而死锁。
     */
    @Insert("""
            INSERT IGNORE INTO offer_cost (offer_id, seller_id, avg_unit_cost, qty_basis, currency, version, updated_at)
            VALUES (#{offerId}, #{sellerId}, #{avg}, #{qty}, #{currency}, 0, #{now})
            """)
    int insertCostIfAbsent(
            @Param("offerId") long offerId,
            @Param("sellerId") long sellerId,
            @Param("avg") BigDecimal avg,
            @Param("qty") BigDecimal qty,
            @Param("currency") String currency,
            @Param("now") LocalDateTime now);

    @Update("""
            UPDATE offer_cost SET avg_unit_cost = #{avg}, qty_basis = #{qty}, version = version + 1, updated_at = #{now}
            WHERE offer_id = #{offerId}
            """)
    int updateCost(
            @Param("offerId") long offerId,
            @Param("avg") BigDecimal avg,
            @Param("qty") BigDecimal qty,
            @Param("now") LocalDateTime now);
}
