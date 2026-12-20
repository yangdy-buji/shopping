package com.yuanyuan.promotion.infrastructure;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 领券身份计数（coupon_claim_identity）与新客名额（new_buyer_quota）。先 INSERT IGNORE 建行再条件更新，
 * 避免先 SELECT … FOR UPDATE 不存在的行导致间隙锁死锁。
 */
@Mapper
public interface IdentityCounterMapper {

    @Insert("INSERT IGNORE INTO coupon_claim_identity (template_id, identity_type, identity_hash, claim_count,"
            + " last_coupon_id, updated_at) VALUES (#{t}, #{type}, #{hash}, 0, 0, #{now})")
    int ensureClaim(
            @Param("t") long templateId,
            @Param("type") String type,
            @Param("hash") String hash,
            @Param("now") LocalDateTime now);

    /** 影响 0 行 = 已达每人限领。 */
    @Update("UPDATE coupon_claim_identity SET claim_count = claim_count + 1, last_coupon_id = #{couponId},"
            + " updated_at = #{now} WHERE template_id = #{t} AND identity_type = #{type} AND identity_hash = #{hash}"
            + " AND claim_count < #{limit}")
    int incClaim(
            @Param("t") long templateId,
            @Param("type") String type,
            @Param("hash") String hash,
            @Param("limit") int limit,
            @Param("couponId") long couponId,
            @Param("now") LocalDateTime now);

    /** 码券随关单作废：最近一次计入的是这张券的身份行回减一次。 */
    @Update("UPDATE coupon_claim_identity SET claim_count = GREATEST(claim_count - 1, 0), updated_at = #{now}"
            + " WHERE template_id = #{t} AND last_coupon_id = #{couponId}")
    int undoClaim(@Param("t") long templateId, @Param("couponId") long couponId, @Param("now") LocalDateTime now);

    @Select("SELECT claim_count FROM coupon_claim_identity WHERE template_id = #{t} AND identity_type = #{type}"
            + " AND identity_hash = #{hash}")
    Integer claimCount(@Param("t") long templateId, @Param("type") String type, @Param("hash") String hash);

    /** 锁住身份计数行直到事务结束（先 ensureClaim 建行再调，不锁不存在的行）；返回当前计数。 */
    @Select("SELECT claim_count FROM coupon_claim_identity WHERE template_id = #{t} AND identity_type = #{type}"
            + " AND identity_hash = #{hash} FOR UPDATE")
    Integer lockClaim(@Param("t") long templateId, @Param("type") String type, @Param("hash") String hash);

    @Select("SELECT last_coupon_id FROM coupon_claim_identity WHERE template_id = #{t} AND identity_type = #{type}"
            + " AND identity_hash = #{hash}")
    Long lastCoupon(@Param("t") long templateId, @Param("type") String type, @Param("hash") String hash);

    @Insert("INSERT IGNORE INTO new_buyer_quota (identity_type, identity_hash, parent_order_no, status, created_at,"
            + " updated_at) VALUES (#{type}, #{hash}, #{no}, 'LOCKED', #{now}, #{now})")
    int insertQuota(
            @Param("type") String type,
            @Param("hash") String hash,
            @Param("no") String parentOrderNo,
            @Param("now") LocalDateTime now);

    @Select("SELECT parent_order_no FROM new_buyer_quota WHERE identity_type = #{type} AND identity_hash = #{hash}")
    String quotaOwner(@Param("type") String type, @Param("hash") String hash);

    @Update("UPDATE new_buyer_quota SET status = 'USED', updated_at = #{now} WHERE parent_order_no = #{no}"
            + " AND status = 'LOCKED'")
    int useQuota(@Param("no") String parentOrderNo, @Param("now") LocalDateTime now);

    @Delete("DELETE FROM new_buyer_quota WHERE parent_order_no = #{no} AND status = 'LOCKED'")
    int releaseQuota(@Param("no") String parentOrderNo);
}
