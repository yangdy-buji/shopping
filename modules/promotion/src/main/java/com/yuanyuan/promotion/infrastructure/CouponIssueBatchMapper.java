package com.yuanyuan.promotion.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 发券批次。 */
@Mapper
public interface CouponIssueBatchMapper extends BaseMapper<CouponIssueBatchRow> {

    @Insert("INSERT IGNORE INTO coupon_issue_batch (batch_no, seller_id, template_id, target_type, buyer_ids, case_no,"
            + " notify, planned, issued, skipped, status, operator_id, version, created_at, updated_at) VALUES"
            + " (#{r.batchNo}, #{r.sellerId}, #{r.templateId}, #{r.targetType}, #{r.buyerIds}, #{r.caseNo}, #{r.notify},"
            + " #{r.planned}, 0, 0, #{r.status}, #{r.operatorId}, 0, #{r.createdAt}, #{r.updatedAt})")
    int insertIgnore(@Param("r") CouponIssueBatchRow row);

    @Update("UPDATE coupon_issue_batch SET status = 'RUNNING', version = version + 1, updated_at = #{now}"
            + " WHERE batch_no = #{no} AND status = 'PENDING'")
    int start(@Param("no") String batchNo, @Param("now") LocalDateTime now);

    @Update("UPDATE coupon_issue_batch SET status = #{status}, issued = #{issued}, skipped = #{skipped},"
            + " fail_reason = #{reason}, version = version + 1, updated_at = #{now} WHERE batch_no = #{no}")
    int finish(
            @Param("no") String batchNo,
            @Param("status") String status,
            @Param("issued") int issued,
            @Param("skipped") int skipped,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);
}
