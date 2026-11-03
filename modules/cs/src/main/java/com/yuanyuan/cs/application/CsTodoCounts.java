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
 * CASE_UNASSIGNED 待分配工单、CASE_SLA_BREACHING 2 小时内到首次响应或解决时限（含已超时）的未结工单、
 * COMPENSATION_PENDING_APPROVAL 待审批赔付单。
 */
@Component
class CsTodoCounts implements TodoCountApi {

    static final Set<String> TYPES = Set.of("CASE_UNASSIGNED", "CASE_SLA_BREACHING", "COMPENSATION_PENDING_APPROVAL");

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
                case "COMPENSATION_PENDING_APPROVAL" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM compensation_order WHERE status = 'PENDING_APPROVAL'")
                                    .query(Long.class)
                                    .single());
                default -> {}
            }
        }
        return out;
    }
}
