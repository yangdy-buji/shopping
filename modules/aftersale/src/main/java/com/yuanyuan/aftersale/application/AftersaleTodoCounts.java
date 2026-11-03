package com.yuanyuan.aftersale.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 售后待办计数（通知与统计 §8 售后行；管理后台 #1、#11；变更 iteration-4 #386）。只读本模块的表，口径与异常队列一致：
 * <ul>
 *   <li>WAIT_SELLER_AUDIT：待审核（政策外申请、INR 核实；丢件 / 退回发件人等买家选择的单不算）
 *   <li>WAIT_SELLER_RECEIVE：退货在途与到仓待验收；RETURN_RECEIVED：到仓待验收
 *   <li>RESHIP_PENDING：补发中；REFUND_FAILED：退款失败或待线下退款
 * </ul>
 */
@Component
class AftersaleTodoCounts implements TodoCountApi {

    static final Set<String> TYPES =
            Set.of("WAIT_SELLER_AUDIT", "WAIT_SELLER_RECEIVE", "RETURN_RECEIVED", "RESHIP_PENDING", "REFUND_FAILED");

    private static final String SELLER = " AND (:seller IS NULL OR seller_id = :seller)";

    private final JdbcClient jdbc;

    AftersaleTodoCounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<String> types() {
        return TYPES;
    }

    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String t : requested(types)) {
            String where = switch (t) {
                case "WAIT_SELLER_AUDIT" ->
                    "status = 'WAIT_SELLER_AUDIT' AND sub_node NOT IN ('LOST_CHOICE', 'RTS_CHOICE')";
                case "WAIT_SELLER_RECEIVE" -> "status = 'WAIT_SELLER_RECEIVE'";
                case "RETURN_RECEIVED" -> "status = 'WAIT_SELLER_RECEIVE' AND sub_node = 'RECEIVED'";
                case "RESHIP_PENDING" -> "status = 'RESHIPPING'";
                case "REFUND_FAILED" -> "status = 'REFUNDING' AND refund_status IN ('FAILED', 'OFFLINE_PENDING')";
                default -> null;
            };
            if (where != null) {
                out.put(
                        t,
                        jdbc.sql("SELECT COUNT(*) FROM aftersale_order WHERE " + where + SELLER)
                                .param("seller", sellerId)
                                .query(Long.class)
                                .single());
            }
        }
        return out;
    }
}
