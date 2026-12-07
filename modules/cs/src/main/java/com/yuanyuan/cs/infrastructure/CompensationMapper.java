package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 赔付单：INSERT IGNORE（uk_source 幂等）+ version 条件更新。 */
@Mapper
public interface CompensationMapper extends BaseMapper<CompensationRow> {

    @Insert(
            "INSERT IGNORE INTO compensation_order (id, compensation_no, source_type, source_no, case_no, aftersale_no, order_no,"
                    + " user_id, seller_id, bearer, `type`, base_amount, `multiple`, amount, currency, payout_method, approval_level, status,"
                    + " switched_from_coupon, reason, created_by, version, created_at, updated_at) VALUES (#{r.id}, #{r.compensationNo},"
                    + " #{r.sourceType}, #{r.sourceNo}, #{r.caseNo}, #{r.aftersaleNo}, #{r.orderNo}, #{r.userId}, #{r.sellerId}, #{r.bearer},"
                    + " #{r.type}, #{r.baseAmount}, #{r.multiple}, #{r.amount}, #{r.currency}, #{r.payoutMethod}, #{r.approvalLevel},"
                    + " #{r.status}, 0, #{r.reason}, #{r.createdBy}, 0, #{r.createdAt}, #{r.updatedAt})")
    int insertIgnore(@Param("r") CompensationRow row);

    @Select("SELECT * FROM compensation_order WHERE compensation_no = #{no}")
    CompensationRow findByNo(@Param("no") String compensationNo);

    @Select("SELECT * FROM compensation_order WHERE source_type = #{type} AND source_no = #{no}")
    CompensationRow findBySource(@Param("type") String sourceType, @Param("no") String sourceNo);

    @Update(
            "UPDATE compensation_order SET status = #{r.status}, payout_method = #{r.payoutMethod}, coupon_id = #{r.couponId},"
                    + " payout_ref = #{r.payoutRef}, switched_from_coupon = #{r.switchedFromCoupon}, approval_comment = #{r.approvalComment},"
                    + " approved_by = #{r.approvedBy}, second_approved_by = #{r.secondApprovedBy}, paid_at = #{r.paidAt},"
                    + " version = version + 1, updated_at = #{r.updatedAt} WHERE id = #{r.id} AND version = #{r.version}")
    int updateGuarded(@Param("r") CompensationRow row);

    /**
     * 取买家的安抚赔付锁行（变更 iteration-5 #829）：upsert 拿行锁到事务结束，同一买家的安抚赔付建单排队，
     * 后到的读累计时能看到先到的那笔。调用方必须在事务里，且在 {@link #goodwillSince} 之前调。
     */
    @Insert("INSERT INTO compensation_goodwill_guard (user_id, updated_at) VALUES (#{userId}, #{now})"
            + " ON DUPLICATE KEY UPDATE updated_at = VALUES(updated_at)")
    int lockGoodwill(@Param("userId") long userId, @Param("now") LocalDateTime now);

    /** 同一买家近 30 天安抚赔付累计（不含驳回、取消）。 */
    @Select("SELECT COALESCE(SUM(amount), 0) FROM compensation_order WHERE user_id = #{userId} AND `type` = 'GOODWILL'"
            + " AND status NOT IN ('REJECTED', 'CANCELLED') AND created_at >= #{since}")
    BigDecimal goodwillSince(@Param("userId") long userId, @Param("since") LocalDateTime since);
}
