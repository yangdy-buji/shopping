package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 投诉明细：主键 case_no，INSERT IGNORE 随工单幂等；裁决按 version 条件更新且只在未裁决时成功。 */
@Mapper
public interface ComplaintMapper extends BaseMapper<ComplaintRow> {

    @Insert(
            "INSERT IGNORE INTO complaint (case_no, target_type, reason_code, description, evidence, appeal_status, version,"
                    + " created_at, updated_at) VALUES (#{r.caseNo}, #{r.targetType}, #{r.reasonCode}, #{r.description}, #{r.evidence},"
                    + " 'NONE', 0, #{r.createdAt}, #{r.updatedAt})")
    int insertIgnore(@Param("r") ComplaintRow row);

    @Select("SELECT * FROM complaint WHERE case_no = #{no}")
    ComplaintRow findByNo(@Param("no") String caseNo);

    @Update(
            "UPDATE complaint SET ruling = #{r.ruling}, ruling_reason = #{r.rulingReason}, dispositions = #{r.dispositions},"
                    + " ruling_request_id = #{r.rulingRequestId}, ruled_by = #{r.ruledBy}, ruled_at = #{r.ruledAt}, version = version + 1,"
                    + " updated_at = #{r.updatedAt} WHERE case_no = #{r.caseNo} AND version = #{r.version} AND ruling IS NULL")
    int rule(@Param("r") ComplaintRow row);

    /** 同一买家同一订单同一原因的未结投诉（返回已有工单，设计 §3.2 第 1 步）。 */
    @Select("SELECT c.case_no FROM cs_case c JOIN complaint p ON p.case_no = c.case_no"
            + " WHERE c.requester_type = 'BUYER' AND c.requester_id = #{buyerId} AND c.order_no = #{orderNo}"
            + " AND c.`type` = 'COMPLAINT' AND p.reason_code = #{reason}"
            + " AND c.status NOT IN ('RESOLVED', 'CLOSED') ORDER BY c.created_at DESC LIMIT 1")
    String openCaseFor(
            @Param("buyerId") long buyerId, @Param("orderNo") String orderNo, @Param("reason") String reason);
}
