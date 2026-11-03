package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 库存流水（只追加；唯一键 (biz_type, biz_no, item_id, warehouse_id) 兼做幂等的最后防线）。 */
@Mapper
public interface StockLogMapper extends BaseMapper<StockLogRow> {

    @Select("""
            SELECT COUNT(*) FROM stock_log WHERE biz_type = #{bizType} AND biz_no = #{bizNo} AND item_id = #{itemId}
            AND warehouse_id = #{warehouseId}
            """)
    long exists(
            @Param("bizType") String bizType,
            @Param("bizNo") String bizNo,
            @Param("itemId") long itemId,
            @Param("warehouseId") long warehouseId);

    /** 某发货单（包裹号）的出库流水（SHIP）：自营 COGS（变更 iteration-4 #400）。 */
    @Select("SELECT * FROM stock_log WHERE biz_type = 'SHIP' AND biz_no = #{bizNo} ORDER BY item_id, warehouse_id")
    List<StockLogRow> shipLogs(@Param("bizNo") String bizNo);

    /**
     * 某订单行历次出库的数量加权成本（只计有成本的流水；4 位小数）：退货入仓按原出库成本冲回 COGS。没有带成本的出库返回 null。
     * 走索引 idx_item_type (item_id, biz_type)。
     */
    @Select("""
            SELECT ROUND(SUM(-delta_committed * unit_cost) / SUM(-delta_committed), 4) FROM stock_log
            WHERE item_id = #{itemId} AND biz_type = 'SHIP' AND unit_cost IS NOT NULL AND delta_committed < 0
            """)
    BigDecimal shippedUnitCost(@Param("itemId") long itemId);
}
