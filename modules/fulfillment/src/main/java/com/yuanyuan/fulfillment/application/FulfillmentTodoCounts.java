package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 履约待办计数（通知与统计 §8 履约行；管理后台 #1 仓库角色；变更 iteration-4 #386）。只读本模块的表。
 *
 * <ul>
 *   <li>LABEL_FAILED：打单失败待处理（待打单且有失败原因）
 *   <li>WAIT_OUTBOUND：已打单待出库
 *   <li>SELLER_SHIP_PENDING / SHIP_DEADLINE_SOON：商家配送待发货 / 24 小时内到发货截止（含已超期）的未出库发货单
 *   <li>SELLER_SHIP_OVERDUE：商家配送已迟发（overdue_flag）仍未发货
 *   <li>LOGISTICS_EXCEPTION：出库包裹轨迹异常；RETURNED_TO_SENDER：退回发件人途中
 *   <li>CLAIM_DEADLINE_SOON：承运商理赔 7 天内截止未提交（与 fulfillment.claim-deadline 同一口径）
 *   <li>VIRTUAL_FULFILLMENT_FAILED：发券 / 发凭证失败待处理（凭证池不足等；迭代 5 切片 5A）
 * </ul>
 */
@Component
class FulfillmentTodoCounts implements TodoCountApi {

    static final Set<String> TYPES = Set.of(
            "LABEL_FAILED",
            "WAIT_OUTBOUND",
            "SELLER_SHIP_PENDING",
            "SHIP_DEADLINE_SOON",
            "SELLER_SHIP_OVERDUE",
            "LOGISTICS_EXCEPTION",
            "RETURNED_TO_SENDER",
            "CLAIM_DEADLINE_SOON",
            "WORK_ORDER_UNASSIGNED",
            "PICKUP_PREP_OVERDUE",
            "PICKUP_TO_PREPARE",
            "PICKUP_TO_CONFIRM",
            "INSTANT_TO_PREPARE",
            "INSTANT_ATTENTION",
            "VIRTUAL_FULFILLMENT_FAILED");

    private final JdbcClient jdbc;
    private final ClaimDeadlineReminder claims;
    private final java.time.Clock clock;

    FulfillmentTodoCounts(JdbcClient jdbc, ClaimDeadlineReminder claims, java.time.Clock clock) {
        this.jdbc = jdbc;
        this.claims = claims;
        this.clock = clock;
    }

    @Override
    public Set<String> types() {
        return TYPES;
    }

    /**
     * 履约待办计数（types 为空时取全部类型，未知类型记 0）：面单失败、待出库、待商家发货、24 小时内到应发日、商家发货逾期、物流异常、
     * 退回发件人（已登记入库的不算）、理赔将截止、上门服务待派、虚拟履约失败。sellerId 为空时不按卖家过滤；包裹类的计数不分卖家。
     */
    @Override
    public Map<String, Long> countTodo(TodoScope scope, Long sellerId, List<String> types) {
        Map<String, Long> out = new LinkedHashMap<>();
        Instant now = clock.instant();
        LocalDateTime nowLdt = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        String seller = " AND (:seller IS NULL OR seller_id = :seller)";
        for (String t : requested(types)) {
            long n = switch (t) {
                case "LABEL_FAILED" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM delivery_order WHERE status = 'PENDING_LABEL'"
                                    + " AND label_fail_reason IS NOT NULL" + seller);
                case "WAIT_OUTBOUND" ->
                    count(sellerId, "SELECT COUNT(*) FROM delivery_order WHERE status = 'LABELED'" + seller);
                case "SELLER_SHIP_PENDING" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM delivery_order WHERE status = 'PENDING_SELLER_SHIP'" + seller);
                case "SHIP_DEADLINE_SOON" ->
                    jdbc.sql("SELECT COUNT(*) FROM delivery_order WHERE status IN"
                                    + " ('PENDING_LABEL', 'PENDING_SELLER_SHIP', 'LABELED', 'PARTIALLY_SHIPPED')"
                                    + " AND current_ship_by IS NOT NULL AND current_ship_by <= :until" + seller)
                            .param("until", nowLdt.plus(24, ChronoUnit.HOURS))
                            .param("seller", sellerId)
                            .query(Long.class)
                            .single();
                case "SELLER_SHIP_OVERDUE" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM delivery_order WHERE overdue_flag = 1 AND status = 'PENDING_SELLER_SHIP'"
                                    + seller);
                case "LOGISTICS_EXCEPTION" ->
                    count(
                            null,
                            "SELECT COUNT(*) FROM package WHERE direction = 'OUTBOUND'"
                                    + " AND status = 'OUTBOUND' AND track_status = 'EXCEPTION'");
                case "RETURNED_TO_SENDER" ->
                    count(
                            null,
                            "SELECT COUNT(*) FROM package WHERE direction = 'OUTBOUND'"
                                    + " AND status = 'OUTBOUND' AND track_status = 'RETURN_TO_SENDER'"
                                    // 已在“退回签收”登记入库的不再算待办（变更 iteration-5 #747）
                                    + " AND (risk_flag IS NULL OR risk_flag <> 'RTS_RECEIVED')");
                case "CLAIM_DEADLINE_SOON" -> claims.countDueSoon();
                // 上门服务：待派（自动派单失败或资质失效，留在 SCHEDULED；迭代 6 切片 6A）
                // 门店自提（cn-#144）：过了预计备好时间；待备货；到期等店员确认包裹还在（与列表同一条件，售后、争议处理中的不算）
                case "PICKUP_PREP_OVERDUE" ->
                    jdbc.sql("SELECT COUNT(*) FROM pickup_order WHERE expected_ready_at < :now"
                                    + " AND refund_requested_at IS NULL AND delivery_no IN (SELECT delivery_no"
                                    + " FROM delivery_order WHERE status = 'PENDING_PICKUP_PREP')" + seller)
                            .param("now", nowLdt)
                            .param("seller", sellerId)
                            .query(Long.class)
                            .single();
                case "PICKUP_TO_PREPARE" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM delivery_order WHERE status = 'PENDING_PICKUP_PREP'" + seller);
                case "PICKUP_TO_CONFIRM" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM pickup_order WHERE delivery_no IN (SELECT delivery_no"
                                    + " FROM delivery_order WHERE status = 'READY_FOR_PICKUP')"
                                    + " AND (cancel_requested_at IS NOT NULL OR (expire_pending_at IS NOT NULL"
                                    + " AND refund_requested_at IS NULL AND delivery_no IN (SELECT delivery_no"
                                    + " FROM delivery_order WHERE status = 'READY_FOR_PICKUP'"
                                    + " AND aftersale_hold IS NULL AND dispute_hold IS NULL)))" + seller);
                // 即时配送（cn-#170）：待备货；叫骑手有问题要店员处理（与列表“待处理”同一条件）
                case "INSTANT_TO_PREPARE" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM delivery_order WHERE status = 'PENDING_INSTANT_PREP'" + seller);
                case "INSTANT_ATTENTION" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM instant_order WHERE attention IS NOT NULL"
                                    + " AND (attention = 'EXTRA_RIDER' OR delivery_no IN (SELECT delivery_no"
                                    + " FROM delivery_order WHERE status IN ('READY_FOR_RIDER', 'SHIPPED')))"
                                    + seller);
                case "WORK_ORDER_UNASSIGNED" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM service_work_order WHERE status = 'SCHEDULED'"
                                    + " AND combined_with IS NULL" + seller);
                // 发券 / 发凭证失败（凭证池不足等，含自动重试中与已转人工；迭代 5 切片 5A）
                case "VIRTUAL_FULFILLMENT_FAILED" ->
                    count(
                            sellerId,
                            "SELECT COUNT(*) FROM fulfillment_order WHERE status = 'FAILED'"
                                    + " AND fulfillment_type IN ('VOUCHER', 'CREDENTIAL')" + seller);
                default -> 0L;
            };
            out.put(t, n);
        }
        return out;
    }

    /** sql 中可含 :seller 参数（为空表示不限卖家）。 */
    private long count(Long sellerId, String sql) {
        var spec = jdbc.sql(sql);
        if (sql.contains(":seller")) {
            spec = spec.param("seller", sellerId);
        }
        return spec.query(Long.class).single();
    }
}
