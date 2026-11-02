package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface StockAdjustmentMapper extends BaseMapper<StockAdjustmentRow> {

    @Select("SELECT * FROM stock_adjustment WHERE seller_id = #{sellerId} AND adjustment_no = #{no} FOR UPDATE")
    StockAdjustmentRow lockByNo(@Param("sellerId") long sellerId, @Param("no") String no);

    @Update("""
            UPDATE stock_adjustment SET status = #{to}, confirmed_at = #{confirmedAt}, updated_at = #{now}
            WHERE id = #{id} AND status = 'DRAFT'
            """)
    int finish(
            @Param("id") long id,
            @Param("to") String to,
            @Param("confirmedAt") LocalDateTime confirmedAt,
            @Param("now") LocalDateTime now);
}
