package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 券模板；发放量与预算条件更新。 */
@Mapper
public interface CouponTemplateMapper extends BaseMapper<CouponTemplateRow> {

    @Update("UPDATE coupon_template SET issued_count = issued_count + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND (total_quantity IS NULL OR issued_count < total_quantity)")
    int incIssued(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update(
            "UPDATE coupon_template SET issued_count = GREATEST(issued_count - 1, 0), updated_at = #{now} WHERE id = #{id}")
    int decIssued(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update("UPDATE coupon_template SET used_amount = used_amount + #{a}, updated_at = #{now}"
            + " WHERE id = #{id} AND (budget IS NULL OR used_amount + #{a} <= budget)")
    int addUsed(@Param("id") long id, @Param("a") BigDecimal amount, @Param("now") LocalDateTime now);

    @Update("UPDATE coupon_template SET used_amount = GREATEST(used_amount - #{a}, 0), updated_at = #{now}"
            + " WHERE id = #{id}")
    int subUsed(@Param("id") long id, @Param("a") BigDecimal amount, @Param("now") LocalDateTime now);

    @Update("UPDATE coupon_template SET budget_alerted = #{pct}, updated_at = #{now}"
            + " WHERE id = #{id} AND budget_alerted < #{pct}")
    int raiseAlert(@Param("id") long id, @Param("pct") int percent, @Param("now") LocalDateTime now);

    @Update("UPDATE coupon_template SET status = 'PAUSED', version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = 'ACTIVE'")
    int pause(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update("UPDATE coupon_template SET status = #{to}, version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = #{from} AND version = #{version}")
    int changeStatus(
            @Param("id") long id,
            @Param("from") String from,
            @Param("to") String to,
            @Param("version") int version,
            @Param("now") LocalDateTime now);
}
