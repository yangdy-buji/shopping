package com.yuanyuan.payment.application;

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
 * 支付待办计数（通知与统计 §8 支付行；管理后台 #1 财务角色；变更 iteration-4 #386）。只读本模块的表：
 * DISPUTE_EVIDENCE_DUE 拒付待举证（OPEN 且未提交证据，含 3 天内到期的在内全部未提交）、REFUND_EXCEPTION_OPEN 退款异常待处理。
 * RECONCILE_DIFF_OPEN 渠道日对账差异待处置（OPEN 与待复核 RESOLVING；跨日待核对 PENDING_NEXT_DAY 不算）、
 * REFUND_OFFLINE_PENDING 线下退款待登记（refund_order OFFLINE_PENDING）。
 */
@Component
class PaymentTodoCounts implements TodoCountApi {

    static final Set<String> TYPES =
            Set.of("DISPUTE_EVIDENCE_DUE", "REFUND_EXCEPTION_OPEN", "RECONCILE_DIFF_OPEN", "REFUND_OFFLINE_PENDING");

    private final JdbcClient jdbc;
    private final Clock clock;

    PaymentTodoCounts(JdbcClient jdbc, Clock clock) {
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
        for (String t : requested(types)) {
            switch (t) {
                case "DISPUTE_EVIDENCE_DUE" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM pay_dispute WHERE status = 'OPEN'"
                                            + " AND evidence_submitted_at IS NULL"
                                            + " AND (evidence_due_by IS NULL OR evidence_due_by > :now)")
                                    .param("now", LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                                    .query(Long.class)
                                    .single());
                case "REFUND_EXCEPTION_OPEN" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM pay_refund_exception WHERE status = 'OPEN'")
                                    .query(Long.class)
                                    .single());
                case "RECONCILE_DIFF_OPEN" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM reconcile_diff WHERE status IN ('OPEN', 'RESOLVING')")
                                    .query(Long.class)
                                    .single());
                case "REFUND_OFFLINE_PENDING" ->
                    out.put(
                            t,
                            jdbc.sql("SELECT COUNT(*) FROM refund_order WHERE status = 'OFFLINE_PENDING'")
                                    .query(Long.class)
                                    .single());
                default -> {}
            }
        }
        return out;
    }
}
