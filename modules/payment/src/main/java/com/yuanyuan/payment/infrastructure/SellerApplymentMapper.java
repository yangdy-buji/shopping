package com.yuanyuan.payment.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 商家进件申请 pay_seller_applyment（iteration-5 #1072）。 */
@Mapper
public interface SellerApplymentMapper {

    @Select("SELECT * FROM pay_seller_applyment WHERE seller_id = #{sellerId}")
    SellerApplymentRow find(@Param("sellerId") long sellerId);

    @Insert("INSERT IGNORE INTO pay_seller_applyment (seller_id, applyment_no, provider, status, account_tail,"
            + " submitted_by, submitted_at, checked_at, created_at, updated_at) VALUES (#{r.sellerId}, #{r.applymentNo},"
            + " #{r.provider}, 'SUBMITTING', #{r.accountTail}, #{r.submittedBy}, #{r.submittedAt}, #{r.submittedAt},"
            + " #{r.submittedAt}, #{r.submittedAt})")
    int insert(@Param("r") SellerApplymentRow row);

    /** 再次提交先占住；影响 0 行说明状态已变或别处正在提交。 */
    @Update("UPDATE pay_seller_applyment SET status = 'SUBMITTING', account_tail = #{r.accountTail},"
            + " submitted_by = #{r.submittedBy}, submitted_at = #{r.submittedAt}, updated_at = #{r.submittedAt},"
            + " version = version + 1 WHERE seller_id = #{r.sellerId} AND version = #{r.version}"
            + " AND status IN ('REJECTED', 'SUBMITTING')")
    int resubmit(@Param("r") SellerApplymentRow row);

    /** 记下渠道的状态；期间又提交过（版本变了）就不记。 */
    @Update("UPDATE pay_seller_applyment SET status = #{status}, action_url = #{actionUrl}, notes = #{notes},"
            + " checked_at = #{now}, updated_at = #{now}, version = version + 1"
            + " WHERE seller_id = #{sellerId} AND version = #{version}")
    int record(
            @Param("sellerId") long sellerId,
            @Param("version") int version,
            @Param("status") String status,
            @Param("actionUrl") String actionUrl,
            @Param("notes") String notes,
            @Param("now") LocalDateTime now);

    /** 核对失败：只推迟下一次，不让查不到的行一直排在最前。 */
    @Update("UPDATE pay_seller_applyment SET checked_at = #{now} WHERE seller_id = #{sellerId}")
    int checked(@Param("sellerId") long sellerId, @Param("now") LocalDateTime now);

    @Select("SELECT * FROM pay_seller_applyment WHERE status IN ('SUBMITTING', 'REVIEWING', 'NEED_VERIFY', 'NEED_SIGN')"
            + " AND checked_at < #{before} ORDER BY checked_at LIMIT 50")
    List<SellerApplymentRow> open(@Param("before") LocalDateTime before);
}
