package com.yuanyuan.cs.infrastructure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 客服工单。建单用 INSERT IGNORE（uk_request 幂等，不先 SELECT … FOR UPDATE 不存在的行）；状态与字段变更一律按 version 条件更新，影响 0 行即并发冲突。
 */
@Mapper
public interface CaseMapper extends BaseMapper<CaseRow> {

    @Insert(
            "INSERT IGNORE INTO cs_case (id, case_no, request_id, `type`, sub_type, channel, source_type, source_no, requester_type,"
                    + " requester_id, parent_order_no, order_no, aftersale_no, offer_id, seller_id, priority, queue_code, status, subject,"
                    + " sla_first_response_at, sla_resolve_at, reopen_count, escalation_level, legal_hold, version, created_at, updated_at)"
                    + " VALUES (#{r.id}, #{r.caseNo}, #{r.requestId}, #{r.type}, #{r.subType}, #{r.channel}, #{r.sourceType}, #{r.sourceNo},"
                    + " #{r.requesterType}, #{r.requesterId}, #{r.parentOrderNo}, #{r.orderNo}, #{r.aftersaleNo}, #{r.offerId}, #{r.sellerId},"
                    + " #{r.priority}, #{r.queueCode}, #{r.status}, #{r.subject}, #{r.slaFirstResponseAt}, #{r.slaResolveAt}, 0, 0, 0, 0,"
                    + " #{r.createdAt}, #{r.updatedAt})")
    int insertIgnore(@Param("r") CaseRow row);

    @Select("SELECT * FROM cs_case WHERE case_no = #{no}")
    CaseRow findByNo(@Param("no") String caseNo);

    @Select("SELECT * FROM cs_case WHERE request_id = #{rid}")
    CaseRow findByRequest(@Param("rid") String requestId);

    /** 整行条件更新（状态、处理人、时限、结案字段）；version 不符返回 0。 */
    @Update("UPDATE cs_case SET status = #{r.status}, assignee_id = #{r.assigneeId}, queue_code = #{r.queueCode},"
            + " order_no = #{r.orderNo}, parent_order_no = #{r.parentOrderNo}, aftersale_no = #{r.aftersaleNo}, seller_id = #{r.sellerId},"
            + " sla_first_response_at = #{r.slaFirstResponseAt}, sla_resolve_at = #{r.slaResolveAt}, sla_paused_at = #{r.slaPausedAt},"
            + " first_responded_at = #{r.firstRespondedAt}, resolved_at = #{r.resolvedAt}, resolution_code = #{r.resolutionCode},"
            + " resolution_summary = #{r.resolutionSummary}, satisfaction = #{r.satisfaction},"
            + " satisfaction_comment = #{r.satisfactionComment}, satisfaction_at = #{r.satisfactionAt}, reopen_count = #{r.reopenCount},"
            + " version = version + 1, updated_at = #{r.updatedAt} WHERE id = #{r.id} AND version = #{r.version}")
    int updateGuarded(@Param("r") CaseRow row);

    /** 法律保留置位 / 解除（不动 version：与状态条件更新互不冲突）；值未变时影响 0 行。 */
    @Update("UPDATE cs_case SET legal_hold = #{hold}, legal_hold_reason = #{reason}, updated_at = #{now}"
            + " WHERE case_no = #{no} AND legal_hold <> #{hold}")
    int setLegalHold(
            @Param("no") String caseNo,
            @Param("hold") int hold,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);

    /** 自动关单候选：结案（resolved_at）满 7 天的 RESOLVED。 */
    @Select(
            "SELECT * FROM cs_case WHERE status = 'RESOLVED' AND resolved_at <= #{before} ORDER BY resolved_at LIMIT #{limit}")
    List<CaseRow> resolvedBefore(@Param("before") LocalDateTime before, @Param("limit") int limit);

    /** 自动关单候选：进入等待买家（sla_paused_at）满 7 天仍无回复的 WAIT_REQUESTER。 */
    @Select(
            "SELECT * FROM cs_case WHERE status = 'WAIT_REQUESTER' AND sla_paused_at <= #{before} ORDER BY sla_paused_at"
                    + " LIMIT #{limit}")
    List<CaseRow> waitingSince(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
