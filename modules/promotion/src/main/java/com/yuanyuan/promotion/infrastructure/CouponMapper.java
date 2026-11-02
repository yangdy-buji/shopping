package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 买家券：状态只按条件更新迁移（设计“领域模型”Coupon 的 lock / use / release / returnAfterRefund / expire / voidBy）。 */
@Mapper
public interface CouponMapper extends BaseMapper<CouponRow> {

    @Update("UPDATE coupon SET status = 'LOCKED', locked_order_no = #{no}, locked_at = #{now}, version = version + 1,"
            + " updated_at = #{now} WHERE id = #{id} AND buyer_id = #{buyerId} AND status = 'AVAILABLE'"
            + " AND valid_from <= #{now} AND valid_to > #{now}")
    int lock(
            @Param("id") long id,
            @Param("buyerId") long buyerId,
            @Param("no") String parentOrderNo,
            @Param("now") LocalDateTime now);

    @Update("UPDATE coupon SET status = 'USED', used_order_no = locked_order_no, used_at = #{now},"
            + " discount_amount = #{d}, version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = 'LOCKED' AND locked_order_no = #{no}")
    int use(
            @Param("id") long id,
            @Param("no") String parentOrderNo,
            @Param("d") BigDecimal discount,
            @Param("now") LocalDateTime now);

    /** 关单释放：未过期回到可用，已过期直接过期。 */
    @Update("UPDATE coupon SET status = IF(valid_to > #{now}, 'AVAILABLE', 'EXPIRED'), locked_order_no = NULL,"
            + " locked_at = NULL, version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = 'LOCKED' AND locked_order_no = #{no}")
    int release(@Param("id") long id, @Param("no") String parentOrderNo, @Param("now") LocalDateTime now);

    /** 优惠码在提交时生成的券随关单作废。 */
    @Update(
            "UPDATE coupon SET status = 'VOIDED', void_reason = #{reason}, locked_order_no = NULL, version = version + 1,"
                    + " updated_at = #{now} WHERE id = #{id} AND status = 'LOCKED' AND locked_order_no = #{no}")
    int voidLocked(
            @Param("id") long id,
            @Param("no") String parentOrderNo,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);

    /** 整单全额退款返还：仍在有效期内回到可用。 */
    @Update("UPDATE coupon SET status = 'AVAILABLE', used_order_no = NULL, used_at = NULL, discount_amount = NULL,"
            + " locked_order_no = NULL, version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status = 'USED' AND used_order_no = #{no} AND valid_to > #{now}")
    int returnAfterRefund(@Param("id") long id, @Param("no") String parentOrderNo, @Param("now") LocalDateTime now);

    /** 运营作废：已使用或锁定中不允许。 */
    @Update("UPDATE coupon SET status = 'VOIDED', void_reason = #{reason}, version = version + 1, updated_at = #{now}"
            + " WHERE id = #{id} AND status IN ('AVAILABLE', 'EXPIRED')")
    int voidCoupon(@Param("id") long id, @Param("reason") String reason, @Param("now") LocalDateTime now);

    @Update("UPDATE coupon SET status = 'EXPIRED', version = version + 1, updated_at = #{now}"
            + " WHERE status = 'AVAILABLE' AND valid_to <= #{now} LIMIT #{limit}")
    int expireBatch(@Param("now") LocalDateTime now, @Param("limit") int limit);

    @Select("SELECT * FROM coupon WHERE status = 'AVAILABLE' AND expiring_notified_at IS NULL"
            + " AND valid_to > #{now} AND valid_to <= #{until} ORDER BY id LIMIT #{limit}")
    List<CouponRow> expiringSoon(
            @Param("now") LocalDateTime now, @Param("until") LocalDateTime until, @Param("limit") int limit);

    @Update("UPDATE coupon SET expiring_notified_at = #{now} WHERE id = #{id} AND expiring_notified_at IS NULL")
    int markExpiringNotified(@Param("id") long id, @Param("now") LocalDateTime now);
}
