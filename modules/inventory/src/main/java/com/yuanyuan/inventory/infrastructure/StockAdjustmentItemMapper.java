package com.yuanyuan.inventory.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface StockAdjustmentItemMapper extends BaseMapper<StockAdjustmentItemRow> {

    /** 该 offer 在其他已确认的期初库存单（OPENING）里出现过的次数（切片 D2：期初只在 offer 第一次出现时给全部已在库数量计价）。 */
    @Select("""
            SELECT COUNT(*) FROM stock_adjustment_item i JOIN stock_adjustment a ON a.adjustment_no = i.adjustment_no
            WHERE i.offer_id = #{offerId} AND a.type = 'OPENING' AND a.status = 'CONFIRMED' AND a.adjustment_no <> #{except}
            """)
    long countOtherConfirmedOpening(@Param("offerId") long offerId, @Param("except") String exceptAdjustmentNo);
}
