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
    @Insert("INSERT INTO stock_lock_tombstone (parent_order_no, reason, created_at, expires_at)"
            + " VALUES (#{no}, #{reason}, #{now}, #{expiresAt})"
            + " ON DUPLICATE KEY UPDATE expires_at = GREATEST(expires_at, VALUES(expires_at))")
    int upsertTombstone(
            @Param("no") String parentOrderNo,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now,
            @Param("expiresAt") LocalDateTime expiresAt);

    @Delete("DELETE FROM stock_lock_tombstone WHERE expires_at <= #{now} LIMIT 1000")
    int purgeTombstones(@Param("now") LocalDateTime now);

    @Select("SELECT default_low_stock_threshold FROM sourcing_setting WHERE seller_id = #{sellerId}")
    BigDecimal defaultLowStockThreshold(@Param("sellerId") long sellerId);

    @Insert(
            "INSERT INTO sourcing_log (id, biz_no, seller_id, ship_to_zip, ship_to_state, candidates, excluded, rule_trace,"
                    + " result, split, fallback_used, created_at) VALUES (#{id}, #{bizNo}, #{sellerId}, #{zip}, #{state},"
                    + " #{candidates}, '[]', #{trace}, #{result}, 0, 0, #{now})")
    int insertSourcingLog(
            @Param("id") long id,
            @Param("bizNo") String bizNo,
            @Param("sellerId") long sellerId,
            @Param("zip") String zip,
            @Param("state") String state,
            @Param("candidates") String candidates,
            @Param("trace") String trace,
            @Param("result") String result,
            @Param("now") LocalDateTime now);

    @Select("SELECT result FROM sourcing_log WHERE biz_no = #{bizNo} ORDER BY created_at DESC LIMIT 1")
    String lastSourcingResult(@Param("bizNo") String bizNo);

    /** 当前移动加权成本（出库、补发、残次处置的流水记 unit_cost）；没有成本记录返回 null。 */
    @Select("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = #{offerId}")
    BigDecimal avgCost(@Param("offerId") long offerId);

    @Select("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = #{offerId} FOR UPDATE")
    BigDecimal lockAvgCost(@Param("offerId") long offerId);

    /**
     * 首次入库建成本行；已存在时不变并返回 0。不能先对不存在的行做 SELECT … FOR UPDATE 再 INSERT：
     * 那样会拿间隙锁，两个不同 offer 的首次入库并发时互相等待插入意向锁而死锁。
     */
    @Insert(
            "INSERT IGNORE INTO offer_cost (offer_id, seller_id, avg_unit_cost, qty_basis, currency, version, updated_at)"
                    + " VALUES (#{offerId}, #{sellerId}, #{avg}, #{qty}, 'USD', 0, #{now})")
    int insertCostIfAbsent(
            @Param("offerId") long offerId,
            @Param("sellerId") long sellerId,
            @Param("avg") BigDecimal avg,
            @Param("qty") BigDecimal qty,
            @Param("now") LocalDateTime now);

    @Update(
            "UPDATE offer_cost SET avg_unit_cost = #{avg}, qty_basis = #{qty}, version = version + 1, updated_at = #{now}"
                    + " WHERE offer_id = #{offerId}")
    int updateCost(
            @Param("offerId") long offerId,
            @Param("avg") BigDecimal avg,
            @Param("qty") BigDecimal qty,
            @Param("now") LocalDateTime now);
}
