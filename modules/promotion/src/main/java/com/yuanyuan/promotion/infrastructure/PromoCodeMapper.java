package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 优惠码：兑换次数与预算条件更新。 */
@Mapper
public interface PromoCodeMapper extends BaseMapper<PromoCodeRow> {

    @Update("UPDATE promo_code SET redeemed_count = redeemed_count + 1, version = version + 1, updated_at = #{now},"
            + " status = IF(max_redemptions IS NOT NULL AND redeemed_count + 1 >= max_redemptions, 'EXHAUSTED', status)"
            + " WHERE id = #{id} AND status = 'ACTIVE'"
            + " AND (max_redemptions IS NULL OR redeemed_count < max_redemptions)")
    int redeem(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update("UPDATE promo_code SET redeemed_count = GREATEST(redeemed_count - 1, 0), version = version + 1,"
            + " status = IF(status = 'EXHAUSTED', 'ACTIVE', status), updated_at = #{now} WHERE id = #{id}")
    int unredeem(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update("UPDATE promo_code SET used_amount = used_amount + #{a}, updated_at = #{now}"
            + " WHERE id = #{id} AND (budget IS NULL OR used_amount + #{a} <= budget)")
    int addUsed(@Param("id") long id, @Param("a") BigDecimal amount, @Param("now") LocalDateTime now);

    @Update("UPDATE promo_code SET used_amount = GREATEST(used_amount - #{a}, 0), updated_at = #{now} WHERE id = #{id}")
    int subUsed(@Param("id") long id, @Param("a") BigDecimal amount, @Param("now") LocalDateTime now);

    @Update("UPDATE promo_code SET alerted = #{pct}, updated_at = #{now} WHERE id = #{id} AND alerted < #{pct}")
    int raiseAlert(@Param("id") long id, @Param("pct") int percent, @Param("now") LocalDateTime now);

    @Update("UPDATE promo_code SET status = 'DISABLED', version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status <> 'DISABLED'")
    int disable(@Param("id") long id, @Param("now") LocalDateTime now);
}
