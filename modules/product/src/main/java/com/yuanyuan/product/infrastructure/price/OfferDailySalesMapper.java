package com.yuanyuan.product.infrastructure.price;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 每日净销量 offer_daily_sales（iteration-4 #338）。 */
@Mapper
public interface OfferDailySalesMapper {

    /** 累加（delta 可为负），结果不低于 0。 */
    @Insert("""
            INSERT INTO offer_daily_sales (offer_id, biz_date, units_sold, updated_at)
            VALUES (#{offerId}, #{bizDate}, GREATEST(0, #{delta}), #{now})
            ON DUPLICATE KEY UPDATE units_sold = GREATEST(0, units_sold + #{delta}), updated_at = #{now}
            """)
    int add(
            @Param("offerId") long offerId,
            @Param("bizDate") LocalDate bizDate,
            @Param("delta") BigDecimal delta,
            @Param("now") LocalDateTime now);

    @Select("SELECT units_sold FROM offer_daily_sales WHERE offer_id = #{offerId} AND biz_date = #{bizDate}")
    BigDecimal unitsSold(@Param("offerId") long offerId, @Param("bizDate") LocalDate bizDate);

    /** 当天 price_daily 已生成时同步回写（事件晚于日快照到达）。 */
    @Update("""
            UPDATE price_daily SET units_sold =
              (SELECT s.units_sold FROM offer_daily_sales s WHERE s.offer_id = #{offerId} AND s.biz_date = #{bizDate})
            WHERE offer_id = #{offerId} AND biz_date = #{bizDate}
            """)
    int syncPriceDaily(@Param("offerId") long offerId, @Param("bizDate") LocalDate bizDate);
}
