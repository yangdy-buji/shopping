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
 * 渠道日对账差异（RECONCILE_DIFF_OPEN）随日对账（另一切片）交付。
 */
@Component
class PaymentTodoCounts implements TodoCountApi {

    static final Set<String> TYPES = Set.of("DISPUTE_EVIDENCE_DUE", "REFUND_EXCEPTION_OPEN");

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
                default -> {}
            }
        }
        return out;
    }
}
