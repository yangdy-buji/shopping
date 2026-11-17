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
                    + " requester_id, parent_order_no, order_no, aftersale_no, offer_id, seller_id, biz_code, priority, queue_code,"
                    + " status, subject,"
                    + " sla_first_response_at, sla_resolve_at, reopen_count, escalation_level, legal_hold, version, created_at, updated_at)"
                    + " VALUES (#{r.id}, #{r.caseNo}, #{r.requestId}, #{r.type}, #{r.subType}, #{r.channel}, #{r.sourceType}, #{r.sourceNo},"
                    + " #{r.requesterType}, #{r.requesterId}, #{r.parentOrderNo}, #{r.orderNo}, #{r.aftersaleNo}, #{r.offerId}, #{r.sellerId},"
                    + " IFNULL(#{r.bizCode}, ''), #{r.priority}, #{r.queueCode}, #{r.status}, #{r.subject}, #{r.slaFirstResponseAt},"
                    + " #{r.slaResolveAt}, 0, 0, 0, 0,"
                    + " #{r.createdAt}, #{r.updatedAt})")
    int insertIgnore(@Param("r") CaseRow row);

    @Select("SELECT * FROM cs_case WHERE case_no = #{no}")
    CaseRow findByNo(@Param("no") String caseNo);

    @Select("SELECT * FROM cs_case WHERE request_id = #{rid}")
    CaseRow findByRequest(@Param("rid") String requestId);

    /** 整行条件更新（状态、处理人、时限、结案字段）；version 不符返回 0。 */
    @Update("UPDATE cs_case SET status = #{r.status}, assignee_id = #{r.assigneeId}, queue_code = #{r.queueCode},"
            + " order_no = #{r.orderNo}, parent_order_no = #{r.parentOrderNo}, aftersale_no = #{r.aftersaleNo}, seller_id = #{r.sellerId},"
            + " biz_code = IFNULL(#{r.bizCode}, biz_code),"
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

    /**
     * 超时升级候选（idx_sla_first / idx_sla_resolve）：未结且未暂停的工单，首次响应或解决截止已过，未到最高级，且从没升级过或上次距今已够间隔。
     */
    @Select("SELECT * FROM cs_case WHERE status IN ('NEW', 'ASSIGNED', 'WAIT_SELLER', 'WAIT_INTERNAL', 'REOPENED')"
            + " AND sla_paused_at IS NULL AND (sla_first_response_at <= #{now} OR sla_resolve_at <= #{now})"
            + " AND escalation_level < #{maxLevel} AND (sla_escalated_at IS NULL OR sla_escalated_at <= #{before})"
            + " ORDER BY id LIMIT #{limit}")
    List<CaseRow> slaDue(
            @Param("now") LocalDateTime now,
            @Param("before") LocalDateTime before,
            @Param("maxLevel") int maxLevel,
            @Param("limit") int limit);

    /** 升级一级（不动 version：与坐席的状态条件更新互不冲突）；级别已变返回 0，防重复升级。 */
    @Update("UPDATE cs_case SET escalation_level = #{next}, sla_escalated_at = #{at}, updated_at = #{at}"
            + " WHERE case_no = #{no} AND escalation_level = #{expect}")
    int escalate(
            @Param("no") String caseNo,
            @Param("expect") int expectLevel,
            @Param("next") int nextLevel,
            @Param("at") LocalDateTime at);

    /** 策略没有下一级：记时间，间隔内不再扫到。 */
    @Update("UPDATE cs_case SET sla_escalated_at = #{at} WHERE case_no = #{no} AND escalation_level = #{expect}")
    int deferEscalation(@Param("no") String caseNo, @Param("expect") int expectLevel, @Param("at") LocalDateTime at);

    /** 自动分派兜底：非 MANUAL 启用队列里没有处理人的 NEW 工单。 */
    @Select("SELECT c.case_no FROM cs_case c JOIN cs_queue q ON q.queue_code = c.queue_code"
            + " WHERE c.status = 'NEW' AND c.assignee_id IS NULL AND q.status = 'ACTIVE' AND q.assign_mode <> 'MANUAL'"
            + " ORDER BY c.id LIMIT #{limit}")
    List<String> unassignedInAutoQueues(@Param("limit") int limit);

    /** 自动关单候选：结案（resolved_at）满 7 天的 RESOLVED。 */
    @Select(
            "SELECT * FROM cs_case WHERE status = 'RESOLVED' AND resolved_at <= #{before} ORDER BY resolved_at LIMIT #{limit}")
    List<CaseRow> resolvedBefore(@Param("before") LocalDateTime before, @Param("limit") int limit);

    /** 自动关单候选：进入等待买家（sla_paused_at）满 7 天仍无回复的 WAIT_REQUESTER。 */
    @Select(
            "SELECT * FROM cs_case WHERE status = 'WAIT_REQUESTER' AND sla_paused_at <= #{before} ORDER BY sla_paused_at"
                    + " LIMIT #{limit}")
    List<CaseRow> waitingSince(@Param("before") LocalDateTime before, @Param("limit") int limit);

    /**
     * 回填用（平台 SPI 计划 A6）：id 大于游标、biz_code 为空串且关联了订单（order_no 或 parent_order_no 非空）的工单，按 id 升序取一批。
     */
    @Select(
            "SELECT id, order_no, parent_order_no FROM cs_case WHERE biz_code = '' AND (order_no <> '' OR parent_order_no <> '')"
                    + " AND id > #{after} ORDER BY id LIMIT #{limit}")
    List<CaseRow> emptyBizCodeAfter(@Param("after") long afterId, @Param("limit") int limit);

    /** 回填：只写 biz_code 仍为空串的工单（幂等；不动 version 与 updated_at，不是业务变更）。 */
    @Update("UPDATE cs_case SET biz_code = #{bizCode} WHERE id = #{id} AND biz_code = ''")
    int fillBizCode(@Param("id") long id, @Param("bizCode") String bizCode);
}
