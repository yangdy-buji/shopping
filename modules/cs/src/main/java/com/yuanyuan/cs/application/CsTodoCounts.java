package com.yuanyuan.cs.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 客服待办计数（通知与统计 §8 客服行；管理后台 #1 客服角色；变更 iteration-4 #386）。只读本模块的表：
 * CASE_UNASSIGNED 待分配工单、CASE_SLA_BREACHING 2 小时内到首次响应或解决时限（含已超时）的未结工单、CASE_ESCALATED 已超时升级未结工单、
 * COMPENSATION_PENDING_APPROVAL 待审批赔付单；迭代 5 切片 5D：COMPLAINT_PENDING_RULING 未裁决的未结投诉、NOTICE_PENDING_REVIEW 待判定的举报与侵权通知、
 * NOTICE_RESTORE_DUE 反通知等待期已届满待法务恢复或维持（读时判定）。
 */
@Component
class CsTodoCounts implements TodoCountApi {

    static final Set<String> TYPES = Set.of(
            "CASE_UNASSIGNED",
            "CASE_SLA_BREACHING",
            "CASE_ESCALATED",
            "COMPENSATION_PENDING_APPROVAL",
            "COMPLAINT_PENDING_RULING",
            "NOTICE_PENDING_REVIEW",
            "NOTICE_RESTORE_DUE");

    private static final String OPEN = "status IN ('NEW', 'ASSIGNED', 'WAIT_SELLER', 'WAIT_INTERNAL', 'REOPENED')";

    private final JdbcClient jdbc;
    private final Clock clock;

    CsTodoCounts(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Set<String> types() {
        return TYPES;
    }

    /**
     * 客服待办计数（types 为空时取全部，未知类型不返回）：未分派工单、2 小时内到响应或解决时限的工单（解决时限暂停的不算）、已升级工单、
     * 待审批赔付、待判定投诉、待审核的通知、等待期已到可恢复的通知。不按卖家过滤。
     */
    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        LocalDateTime soon =
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).plusHours(2);
        for (String t : requested(types)) {
            switch (t) {
                case "CASE_UNASSIGNED" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM cs_case WHERE " + OPEN + " AND assignee_id IS NULL")
                                    .query(Long.class)
                                    .single());
                case "CASE_SLA_BREACHING" ->
                    out.put(
                            t,
                            jdbc.sql(
                                            "SELECT COUNT(*) FROM cs_case WHERE " + OPEN
                                                    + " AND ((sla_first_response_at IS NOT NULL AND sla_first_response_at <= :soon)"
                                                    + " OR (sla_resolve_at IS NOT NULL AND sla_paused_at IS NULL AND sla_resolve_at <= :soon))")
                                    .param("soon", soon)
                                    .query(Long.class)
                                    .single());
                case "CASE_ESCALATED" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM cs_case WHERE " + OPEN + " AND escalation_level > 0")
                                    .query(Long.class)
                                    .single());
                case "COMPENSATION_PENDING_APPROVAL" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM compensation_order WHERE status = 'PENDING_APPROVAL'")
                                    .query(Long.class)
                                    .single());
                case "COMPLAINT_PENDING_RULING" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM cs_case c JOIN complaint p ON p.case_no = c.case_no WHERE c."
                                            + OPEN + " AND p.ruling IS NULL")
                                    .query(Long.class)
                                    .single());
                case "NOTICE_PENDING_REVIEW" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM report_notice n JOIN cs_case c ON c.case_no = n.case_no"
                                            + " WHERE n.stage = 'RECEIVED' AND n.reviewed_at IS NULL AND c." + OPEN)
                                    .query(Long.class)
                                    .single());
                case "NOTICE_RESTORE_DUE" ->
                    out.put(
                            t,
                            jdbc.sql(
                                            "SELECT COUNT(*) FROM report_notice WHERE stage = 'WAITING_PERIOD' AND restore_due_at <= :now")
                                    .param("now", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                                    .query(Long.class)
                                    .single());
                default -> {}
            }
        }
        return out;
    }
}
