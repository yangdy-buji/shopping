package com.yuanyuan.product.infrastructure.price;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface OfferPriceMapper extends BaseMapper<OfferPriceRow> {

    /** 有标准价或限时价的 offer（每日快照的扫描范围），按 offer_id 游标翻页。 */
    @Select("""
            SELECT DISTINCT offer_id FROM offer_price WHERE price_type IN ('REGULAR', 'SALE')
            AND status <> 'CANCELED' AND offer_id > #{after} ORDER BY offer_id LIMIT #{limit}""")
    List<Long> pricedOfferIds(@Param("after") long after, @Param("limit") int limit);
}
