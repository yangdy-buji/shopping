package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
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
}
