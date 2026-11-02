package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 活动；预算一律条件更新（影响 0 行即用尽），不先查后改。 */
@Mapper
public interface PromotionMapper extends BaseMapper<PromotionRow> {

    @Update("UPDATE promotion SET used_amount = used_amount + #{a}, updated_at = #{now}"
            + " WHERE id = #{id} AND (budget IS NULL OR used_amount + #{a} <= budget)")
    int addUsed(@Param("id") long id, @Param("a") BigDecimal amount, @Param("now") LocalDateTime now);

    @Update("UPDATE promotion SET used_amount = GREATEST(used_amount - #{a}, 0), updated_at = #{now} WHERE id = #{id}")
    int subUsed(@Param("id") long id, @Param("a") BigDecimal amount, @Param("now") LocalDateTime now);

    /** 告警档只升不降：返回 1 表示本次应发 BudgetAlert。 */
    @Update(
            "UPDATE promotion SET budget_alerted = #{pct}, updated_at = #{now} WHERE id = #{id} AND budget_alerted < #{pct}")
    int raiseAlert(@Param("id") long id, @Param("pct") int percent, @Param("now") LocalDateTime now);

    /** 预算用尽自动暂停（设计“用尽时 … 置为 PAUSED”）。 */
    @Update("UPDATE promotion SET status = 'PAUSED', version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status IN ('ACTIVE', 'SCHEDULED')")
    int pause(@Param("id") long id, @Param("now") LocalDateTime now);

    @Update("UPDATE promotion SET status = #{to}, version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = #{from} AND version = #{version}")
    int changeStatus(
            @Param("id") long id,
            @Param("from") String from,
            @Param("to") String to,
            @Param("version") int version,
            @Param("now") LocalDateTime now);
}
