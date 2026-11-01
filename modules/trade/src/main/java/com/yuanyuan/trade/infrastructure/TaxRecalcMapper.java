package com.yuanyuan.trade.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 税务补算记录的登记与条件更新（WHERE 当前状态 + version，影响 0 行即被并发处理）。 */
@Mapper
public interface TaxRecalcMapper extends BaseMapper<TaxRecalcRow> {

    /** 登记（OrderPaid 重复投递幂等）。 */
    @Insert(
            "INSERT IGNORE INTO order_tax_recalc (id, order_no, parent_order_no, ship_to_state, currency, estimated_tax,"
                    + " estimated_fee, status, attempts, paid_at, created_at, updated_at, version) VALUES (#{r.id}, #{r.orderNo},"
                    + " #{r.parentOrderNo}, #{r.shipToState}, #{r.currency}, #{r.estimatedTax}, #{r.estimatedFee}, 'PENDING', 0,"
                    + " #{r.paidAt}, #{r.createdAt}, #{r.updatedAt}, 0)")
    int enroll(@Param("r") TaxRecalcRow row);

    /** 有待补算子单的父单（游标按父单号升序）。 */
    @Select("SELECT DISTINCT parent_order_no FROM order_tax_recalc WHERE status IN ('PENDING', 'QUOTED')"
            + " AND parent_order_no > #{after} ORDER BY parent_order_no LIMIT #{limit}")
    List<String> pendingParents(@Param("after") String after, @Param("limit") int limit);

    @Update("UPDATE order_tax_recalc SET attempts = attempts + 1, last_error = #{error}, version = version + 1,"
            + " updated_at = #{now} WHERE id = #{id} AND status = 'PENDING' AND version = #{version}")
    int markAttemptFailed(
            @Param("id") long id,
            @Param("version") int version,
            @Param("error") String error,
            @Param("now") LocalDateTime now);

    @Update(
            "UPDATE order_tax_recalc SET status = 'QUOTED', engine_tax = #{tax}, engine_fee = #{fee}, diff_amount = #{diff},"
                    + " calculation_id = #{calc}, attempts = attempts + 1, last_error = NULL, quoted_at = #{now}, version = version + 1,"
                    + " updated_at = #{now} WHERE id = #{id} AND status = 'PENDING' AND version = #{version}")
    int markQuoted(
            @Param("id") long id,
            @Param("version") int version,
            @Param("tax") BigDecimal engineTax,
            @Param("fee") BigDecimal engineFee,
            @Param("diff") BigDecimal diff,
            @Param("calc") String calculationId,
            @Param("now") LocalDateTime now);

    @Update(
            "UPDATE order_tax_recalc SET status = 'COMMITTED', committed_at = #{now}, last_error = NULL, version = version + 1,"
                    + " updated_at = #{now} WHERE id = #{id} AND status = 'QUOTED' AND version = #{version}")
    int markCommitted(@Param("id") long id, @Param("version") int version, @Param("now") LocalDateTime now);

    @Update("UPDATE order_tax_recalc SET last_error = #{error}, version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = 'QUOTED' AND version = #{version}")
    int markCommitFailed(
            @Param("id") long id,
            @Param("version") int version,
            @Param("error") String error,
            @Param("now") LocalDateTime now);

    /** 已重算但迟迟提交不了、计算即将过期（Stripe Tax 计算 90 天内可提交）：退回 PENDING 重新计算。 */
    @Update(
            "UPDATE order_tax_recalc SET status = 'PENDING', calculation_id = NULL, version = version + 1, updated_at = #{now}"
                    + " WHERE id = #{id} AND status = 'QUOTED' AND version = #{version}")
    int requeue(@Param("id") long id, @Param("version") int version, @Param("now") LocalDateTime now);
}
