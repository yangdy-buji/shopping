package com.yuanyuan.promotion.infrastructure;

import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 父单优惠占用（迭代 2 空实现）。先 INSERT IGNORE 建行再条件更新，避免先 SELECT … FOR UPDATE 不存在的行导致间隙锁死锁。 */
@Mapper
public interface PromotionOrderLockMapper {

    @Select(
            "SELECT parent_order_no, buyer_id, status, discount, currency, tombstone_until, version, created_at, updated_at"
                    + " FROM promotion_order_lock WHERE parent_order_no = #{no}")
    PromotionOrderLockRow find(@Param("no") String parentOrderNo);

    @Insert(
            "INSERT IGNORE INTO promotion_order_lock (parent_order_no, buyer_id, status, discount, currency, version,"
                    + " created_at, updated_at) VALUES (#{no}, #{buyerId}, 'LOCKED', #{discount}, #{currency}, 0, #{now}, #{now})")
    int insertLocked(
            @Param("no") String parentOrderNo,
            @Param("buyerId") Long buyerId,
            @Param("discount") BigDecimal discount,
            @Param("currency") String currency,
            @Param("now") LocalDateTime now);

    /** 墓碑过期后的重新锁定（条件更新）。 */
    @Update("UPDATE promotion_order_lock SET status = 'LOCKED', buyer_id = #{buyerId}, discount = #{discount},"
            + " tombstone_until = NULL, version = version + 1, updated_at = #{now}"
            + " WHERE parent_order_no = #{no} AND status = 'RELEASED' AND version = #{version}")
    int relock(
            @Param("no") String parentOrderNo,
            @Param("version") int version,
            @Param("buyerId") Long buyerId,
            @Param("discount") BigDecimal discount,
            @Param("now") LocalDateTime now);

    @Update("UPDATE promotion_order_lock SET status = 'USED', version = version + 1, updated_at = #{now}"
            + " WHERE parent_order_no = #{no} AND status = 'LOCKED'")
    int markUsed(@Param("no") String parentOrderNo, @Param("now") LocalDateTime now);

    /** 释放：未锁定也写一行 RELEASED（空回滚 + 墓碑）；已释放的刷新墓碑期限。 */
    @Insert("INSERT INTO promotion_order_lock (parent_order_no, status, discount, currency, tombstone_until, version,"
            + " created_at, updated_at) VALUES (#{no}, 'RELEASED', 0, #{currency}, #{until}, 0, #{now}, #{now})"
            + " ON DUPLICATE KEY UPDATE status = 'RELEASED', tombstone_until = #{until}, version = version + 1,"
            + " updated_at = #{now}")
    int releaseIn(
            @Param("no") String parentOrderNo,
            @Param("until") LocalDateTime until,
            @Param("now") LocalDateTime now,
            @Param("currency") String currency);

    /** 墓碑行币种为站点币种（cn-#71；原写死 USD）。 */
    default int release(String parentOrderNo, LocalDateTime until, LocalDateTime now) {
        return releaseIn(parentOrderNo, until, now, SiteContext.currencyCode());
    }
}
