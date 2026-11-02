package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 优惠占用流水。 */
@Mapper
public interface PromotionUsageMapper extends BaseMapper<PromotionUsageRow> {

    @Update("UPDATE promotion_usage SET status = #{to}, version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = #{from}")
    int transit(
            @Param("id") long id, @Param("from") String from, @Param("to") String to, @Param("now") LocalDateTime now);

    /** 退款冲回分摊累加，不超过占用额。 */
    @Update("UPDATE promotion_usage SET refunded_amount = LEAST(amount, refunded_amount + #{a}), version = version + 1,"
            + " updated_at = #{now} WHERE id = #{id}")
    int addRefunded(@Param("id") long id, @Param("a") BigDecimal amount, @Param("now") LocalDateTime now);

    /** 墓碑过期后同父单号重新锁定：清掉已释放的旧占用。 */
    @Delete("DELETE FROM promotion_usage WHERE parent_order_no = #{no} AND status = 'RELEASED'")
    int deleteReleased(@Param("no") String parentOrderNo);
}
